package com.jaac.avoqado_tpv.features.refund.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.refund.domain.canKeepStaffTip
import com.jaac.avoqado_tpv.features.refund.domain.resolveRefundTipSelection
import com.jaac.avoqado_tpv.features.refund.domain.topeDelReembolso
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Refund Confirmation Screen
 *
 * Square POS Pattern:
 * User reviews refund details before processing. This is a critical checkpoint
 * to prevent accidental refunds and ensure proper reason documentation.
 *
 * **Multi-Merchant Critical:**
 * ⚠️ The refund MUST use the same merchantAccountId from the original payment.
 * This is validated in the caller (PaymentsScreen/PaymentDetailBottomSheet).
 *
 * **Flow:**
 * PaymentsScreen → PaymentDetailBottomSheet → RefundConfirmationScreen → PaymentScreen (TransType.REFUND)
 *
 * @param paymentId Original payment ID
 * @param orderNumber Order number (if applicable)
 * @param originalAmount Original payment total
 * @param originalTipAmount Original tip amount
 * @param paymentMethod Payment method (CARD, CASH, etc.)
 * @param createdAt Payment timestamp
 * @param merchantAccountId Merchant account (CRITICAL for multi-merchant)
 * @param blumonSerialNumber Terminal serial (required for SDK)
 * @param refundedAmount Amount already refunded (for partial refund tracking)
 * @param allowPartialRefund When false the partial-refund toggle is hidden and only a
 *   FULL refund can be requested. Nexgo/AngelPay passes false: the AngelPay SDK
 *   post-operations always return the ORIGINAL sale amount, so a partial request
 *   would over-refund the cardholder (P0 fix 2026-07-09).
 * @param supportsSaleOnlyRefund Whether this processor can return only the sale while
 *   leaving the staff tip untouched. False for Nexgo/AngelPay full-only refunds.
 * @param pedidoDeLaCaja Lo que se eligió en la caja (POS → TPV): fijo, sin interruptores, hasta tocar «Elegir otro importe». Null = se elige aquí.
 * @param onNavigateBack Called when user cancels/goes back
 * @param onConfirmRefund Called when user confirms refund (amount, reason)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefundConfirmationScreen(
    paymentId: String,
    orderNumber: String?,
    originalAmount: BigDecimal,
    originalTipAmount: BigDecimal,
    paymentMethod: String,
    createdAt: Instant,
    merchantAccountId: String,
    blumonSerialNumber: String,
    refundedAmount: BigDecimal = BigDecimal.ZERO,
    isProcessing: Boolean = false,
    allowPartialRefund: Boolean = true,
    supportsSaleOnlyRefund: Boolean = true,
    pedidoDeLaCaja: ImportePedido? = null,
    onNavigateBack: () -> Unit,
    onConfirmRefund: (
        amount: BigDecimal,
        reason: RefundReason,
        tipRefundCents: Int?,
    ) -> Unit,
) {
    var eligeAqui by rememberSaveable { mutableStateOf(false) }
    val pedido = pedidoDeLaCaja.takeUnless { eligeAqui }

    // Calculate refundable amount
    val maxRefundable = (originalAmount - refundedAmount).coerceAtLeast(BigDecimal.ZERO)
    val hasPartialRefund = refundedAmount > BigDecimal.ZERO
    val canKeepTip = canKeepStaffTip(
        originalTotalAmount = originalAmount,
        originalTipAmount = originalTipAmount,
        alreadyRefundedAmount = refundedAmount,
        supportsSaleOnlyRefund = supportsSaleOnlyRefund,
    )

    // State
    var refundAmountText by remember { mutableStateOf((pedido?.amount ?: maxRefundable).setScale(2, RoundingMode.HALF_UP).toString()) }
    var selectedReason by remember { mutableStateOf(RefundReason.CUSTOMER_REQUEST) }
    var isPartialRefund by remember { mutableStateOf(false) }
    var showError by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    // Default ON → backend default (proportional split between sale and tip).
    // OFF → we send tipRefundCents=0 so the staff tip ledger stays intact.
    // Only surfaced when the original payment has a tip.
    var includeTip by remember { mutableStateOf(true) }

    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()

    // Parse and validate amount
    val refundAmount = remember(refundAmountText) {
        try {
            BigDecimal(refundAmountText.ifBlank { "0" }).setScale(2, RoundingMode.HALF_UP)
        } catch (e: Exception) {
            BigDecimal.ZERO
        }
    }

    val tope = topeDelReembolso(originalAmount, originalTipAmount, refundedAmount, includeTip, canKeepTip)
    val isValidAmount = refundAmount > BigDecimal.ZERO && refundAmount <= tope
    // Debajo de otra pantalla pudo quedarse mientras este cobro se reembolsaba por otro lado: su total y su propina ya son otros.
    val alAbrir = rememberSaveable { RefundRecorder.cuantosDe(paymentId) }
    val yaHuboOtro = remember { RefundRecorder.cuantosDe(paymentId) != alAbrir }

    // Currency formatter
    val currencyFormatter = remember {
        NumberFormat.getCurrencyInstance(Locale("es", "MX")).apply {
            maximumFractionDigits = 2
            minimumFractionDigits = 2
        }
    }

    // Date formatter
    val dateFormatter = remember {
        DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm")
            .withZone(com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO)
    }

    Scaffold(
        topBar = {
            com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar(
                title = "Confirmar reembolso",
                onNavigationClick = onNavigateBack
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ═══════════════════════════════════════════════════════════════
            // WARNING BANNER
            // ═══════════════════════════════════════════════════════════════
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "Esta acción no se puede deshacer. Se le reembolsa al cliente.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            // ═══════════════════════════════════════════════════════════════
            // ORIGINAL PAYMENT INFO
            // ═══════════════════════════════════════════════════════════════
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 1.dp
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Pago original",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Amount
                    InfoRow(
                        label = "Monto total",
                        value = currencyFormatter.format(originalAmount)
                    )

                    if (originalTipAmount > BigDecimal.ZERO) {
                        InfoRow(
                            label = "Propina incluida",
                            value = currencyFormatter.format(originalTipAmount)
                        )
                    }

                    // Order number
                    if (!orderNumber.isNullOrBlank()) {
                        InfoRow(label = "Folio", value = orderNumber)
                    }

                    // Payment method
                    InfoRow(label = "Forma de pago", value = paymentMethod)

                    // Date
                    InfoRow(label = "Fecha", value = dateFormatter.format(createdAt))

                    // Partial refund status
                    if (hasPartialRefund) {
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(modifier = Modifier.height(8.dp))
                        InfoRow(
                            label = "Ya reembolsado",
                            value = currencyFormatter.format(refundedAmount),
                            valueColor = MaterialTheme.colorScheme.error
                        )
                        InfoRow(
                            label = "Disponible para reembolso",
                            value = currencyFormatter.format(maxRefundable),
                            valueColor = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }

            // ═══════════════════════════════════════════════════════════════
            // REFUND AMOUNT
            // ═══════════════════════════════════════════════════════════════
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 1.dp
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Monto a reembolsar",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Partial refund toggle — hidden when the processor only supports
                    // full refunds (AngelPay/Nexgo): the SDK ignores custom amounts.
                    if (allowPartialRefund && pedido == null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Reembolso parcial",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Switch(
                                checked = isPartialRefund,
                                onCheckedChange = { checked ->
                                    isPartialRefund = checked
                                    if (!checked) {
                                        // Reset to full refundable amount
                                        refundAmountText = tope.setScale(2, RoundingMode.HALF_UP).toString()
                                    }
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    if (isPartialRefund) {
                        // Amount input for partial refund
                        OutlinedTextField(
                            value = refundAmountText,
                            onValueChange = { newValue ->
                                // Only allow valid decimal input
                                if (newValue.isEmpty() || newValue.matches(Regex("^\\d*\\.?\\d{0,2}$"))) {
                                    refundAmountText = newValue
                                }
                            },
                            label = { Text("Monto") },
                            prefix = { Text("$") },
                            supportingText = {
                                Text("Máximo: ${currencyFormatter.format(tope)}")
                            },
                            isError = !isValidAmount && refundAmountText.isNotBlank(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { focusManager.clearFocus() }
                            ),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        // Full refund display
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                        ) {
                            Text(
                                text = currencyFormatter.format(refundAmount),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp)
                            )
                        }
                    }
                    if (yaHuboOtro) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Este cobro ya se reembolsó desde otra pantalla. Regresa y ábrelo otra vez en «Pagos».",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (pedido != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            // La caja pide comparar esta frase cuando no supo si la terminal abrió: cada reparto de la propina lleva la suya.
                            text = when {
                                !isValidAmount -> "A este cobro le quedan ${currencyFormatter.format(tope)} por reembolsar."
                                originalTipAmount <= BigDecimal.ZERO -> "Es el importe que se eligió en la caja."
                                pedido.tipRefundCents == null -> "Es el importe que se eligió en la caja. Incluye la propina."
                                pedido.tipRefundCents == 0 -> "Es el importe que se eligió en la caja. La propina no se reembolsa."
                                else -> "Es el importe que se eligió en la caja, con " +
                                    "${currencyFormatter.format(BigDecimal.valueOf(pedido.tipRefundCents.toLong(), 2))} de propina."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isValidAmount) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                        // El pago puede volver a abrirse sin la caja, horas después: aquí se suelta lo que se eligió allá.
                        TextButton(
                            onClick = {
                                eligeAqui = true
                                refundAmountText = maxRefundable.setScale(2, RoundingMode.HALF_UP).toString()
                            },
                            enabled = !isProcessing,
                        ) { Text("Elegir otro importe") }
                    }
                }
            }

            // ═══════════════════════════════════════════════════════════════
            // TIP INCLUDE TOGGLE — only when the processor can return the sale alone and
            // no prior refund has made the remaining sale/tip split ambiguous.
            // ═══════════════════════════════════════════════════════════════
            if (canKeepTip && pedido == null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    tonalElevation = 1.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = includeTip,
                            onCheckedChange = { checked ->
                                includeTip = checked
                                if (!checked) {
                                    val selection = resolveRefundTipSelection(
                                        requestedAmount = refundAmount,
                                        originalTotalAmount = originalAmount,
                                        originalTipAmount = originalTipAmount,
                                        alreadyRefundedAmount = refundedAmount,
                                        includeTip = false,
                                        supportsSaleOnlyRefund = supportsSaleOnlyRefund,
                                    )
                                    refundAmountText = selection.amount
                                        .setScale(2, RoundingMode.HALF_UP)
                                        .toString()
                                    isPartialRefund = selection.amount < maxRefundable
                                } else if (!isPartialRefund) {
                                    refundAmountText = maxRefundable.setScale(2, RoundingMode.HALF_UP).toString()
                                }
                            },
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Incluir propina en el reembolso",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (includeTip) {
                                    "Se divide proporcionalmente entre venta y propina del pago original."
                                } else {
                                    "Solo se reembolsa el producto; la propina queda intacta."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = currencyFormatter.format(originalTipAmount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // ═══════════════════════════════════════════════════════════════
            // REFUND REASON
            // ═══════════════════════════════════════════════════════════════
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 1.dp
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .selectableGroup()
                ) {
                    Text(
                        text = "Motivo del reembolso",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    RefundReason.values().forEach { reason ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selectedReason == reason,
                                    onClick = { selectedReason = reason },
                                    role = Role.RadioButton
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedReason == reason,
                                onClick = null // handled by selectable
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = reason.displayName,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = reason.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Error message
            if (showError) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // ═══════════════════════════════════════════════════════════════
            // ACTION BUTTONS
            // ═══════════════════════════════════════════════════════════════
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Confirm button
                Button(
                    onClick = {
                        // Validate
                        if (!isValidAmount) {
                            showError = true
                            errorMessage = "El monto de reembolso debe ser mayor a $0 y menor o igual a ${currencyFormatter.format(tope)}"
                            return@Button
                        }

                        showError = false
                        if (pedido != null) {
                            onConfirmRefund(refundAmount, selectedReason, pedido.tipRefundCents)
                            return@Button
                        }
                        val selection = resolveRefundTipSelection(
                            requestedAmount = refundAmount,
                            originalTotalAmount = originalAmount,
                            originalTipAmount = originalTipAmount,
                            alreadyRefundedAmount = refundedAmount,
                            includeTip = includeTip,
                            supportsSaleOnlyRefund = supportsSaleOnlyRefund,
                        )
                        onConfirmRefund(selection.amount, selectedReason, selection.tipRefundCents)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    enabled = isValidAmount && !yaHuboOtro && !isProcessing
                ) {
                    if (isProcessing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onError
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Procesando...",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Reembolsar ${currencyFormatter.format(refundAmount)}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Cancel button
                OutlinedButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isProcessing
                ) {
                    Text("Cancelar")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/**
 * Info Row Component
 */
@Composable
private fun InfoRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = valueColor
        )
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// PREVIEWS
// ═══════════════════════════════════════════════════════════════════════════

@Preview(showBackground = true)
@Composable
private fun RefundConfirmationScreenPreview() {
    AvoqadoTheme {
        RefundConfirmationScreen(
            paymentId = "payment-123",
            orderNumber = "ORD-001",
            originalAmount = BigDecimal("150.00"),
            originalTipAmount = BigDecimal("25.00"),
            paymentMethod = "Tarjeta",
            createdAt = Instant.now(),
            merchantAccountId = "merchant-abc",
            blumonSerialNumber = "PAX123456",
            onNavigateBack = {},
            onConfirmRefund = { _, _, _ -> }
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun RefundConfirmationScreenPartialPreview() {
    AvoqadoTheme {
        RefundConfirmationScreen(
            paymentId = "payment-456",
            orderNumber = null,
            originalAmount = BigDecimal("200.00"),
            originalTipAmount = BigDecimal.ZERO,
            paymentMethod = "Tarjeta",
            createdAt = Instant.now(),
            merchantAccountId = "merchant-xyz",
            blumonSerialNumber = "PAX789012",
            refundedAmount = BigDecimal("50.00"),
            onNavigateBack = {},
            onConfirmRefund = { _, _, _ -> }
        )
    }
}
