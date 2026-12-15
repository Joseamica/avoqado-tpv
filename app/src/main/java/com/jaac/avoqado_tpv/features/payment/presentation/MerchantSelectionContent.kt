package com.jaac.avoqado_tpv.features.payment.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.CurrencyBitcoin
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.features.onlineorders.presentation.FaltaDelCobro
import com.jaac.avoqado_tpv.features.onlineorders.presentation.FolioDelCobro
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoLoadingOverlay
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveScaffold
import com.jaac.avoqado_tpv.core.presentation.components.LocalResponsiveSizes
import com.jaac.avoqado_tpv.core.presentation.navigation.AppNavigationEntryPoint
import com.jaac.avoqado_tpv.core.util.importeConDosDecimales
import com.jaac.avoqado_tpv.features.payment.domain.avisoAlConfirmarEfectivo
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.EntryPointAccessors
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEnvironment

/**
 * Merchant selection screen - Final step before payment processing
 *
 * **Flow:**
 * 1. Shows payment summary (total, tip, rating)
 * 2. User selects merchant account
 * 3. User clicks "Procesar Pago" to start payment
 *
 * **Design:**
 * Simple merchant button grid with payment summary
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MerchantSelectionContent(
    modifier: Modifier = Modifier,
    subtotalAmount: String,
    totalAmount: String,
    tipAmount: String,
    rating: Int?,
    merchants: List<MerchantAccount>,
    currentMerchant: MerchantAccount?,
    merchantSwitchingLoading: Boolean,
    merchantSwitchMessage: String? = null,
    onSelectMerchant: (MerchantAccount) -> Unit,
    onStartPayment: () -> Unit,
    onStartPaymentWithMsi: (Int?) -> Unit = { onStartPayment() },
    onStartCashPayment: () -> Unit,
    onStartCryptoPayment: () -> Unit = {},  // 🪙 Crypto payment callback (B4Bit)
    onNavigateBack: (() -> Unit)? = null,
    showCashOption: Boolean = true,  // 🥝 Show/hide cash button
    showCryptoOption: Boolean = false,  // 🪙 Show/hide crypto button (B4Bit)
    enableMsiPromotions: Boolean = false,
    hideAccountSelector: Boolean = false,  // 🥝 KIOSK: Hide merchant list when default is pre-configured
    avisoDeFalla: String? = null,  // 🪑 hz:d9cc7052:D2: por qué no salió la tarjeta; en color de falla, no en el del aviso de cuentas
    routingBannerMessage: String? = null,  // 🧭 MERCHANT_ROUTING_RULES: "showing all accounts" notice when no rule matched
    // 🧭 D3 (Nexgo, 12-nov): con UNA cuenta que todavía no está elegida, se muestra la lista (una tarjeta) para que la cajera
    // la toque; si no, la vista simple deja «Tarjeta» apagada sin forma de elegir. Por default false: la PAX queda igual.
    mostrarListaConUnaCuenta: Boolean = false,
    // T26: el efectivo puede tener su propio bloqueo (AngelPay: la auth en fondo no lo apaga).
    // Por default es el mismo que el de la tarjeta → Blumon y el kiosco quedan idénticos.
    cashSwitchingLoading: Boolean = merchantSwitchingLoading,
    // 💵 D2 «Cobrar sin red» (21-oct-2026): no nulo ⇒ sólo efectivo. Tarjeta, MSI y cripto en gris con este
    // texto debajo; el efectivo sigue encendido y la lista de cuentas no se muestra (el efectivo no la usa).
    motivoSinTarjeta: String? = null,
    // 🧾 Tienda híbrida (mockup 2d): «Folio W7K3P · Ana» bajo el monto cuando se cobra un folio.
    folio: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio? = null,
) {
    // D20 (N86, 4-nov): tras «Reintentar», el segundo toque de un doble toque caía en esta lista y elegía OTRA cuenta de cobro. Los toques
    // del primer segundo después de abrirla no cuentan: ni eligen cuenta ni arrancan un cobro.
    val abiertaEn = remember { android.os.SystemClock.uptimeMillis() }
    val aceptaToque = { SeleccionDeCuenta.aceptaToque(abiertaEn, android.os.SystemClock.uptimeMillis()) }
    // 💵 State for cash payment confirmation dialog
    var showCashConfirmationDialog by remember { mutableStateOf(false) }
    var showPromotionDialog by remember { mutableStateOf(false) }
    var showMsiDialog by remember { mutableStateOf(false) }
    val availableMsiMonths = if (enableMsiPromotions) {
        currentMerchant?.availableMsiMonths.orEmpty()
    } else {
        emptyList()
    }
    // 🪙 B4Bit crypto minimum amount is $20 MXN — reject below and show explanatory dialog
    var showCryptoMinAmountDialog by remember { mutableStateOf(false) }
    val cryptoMeetsMinAmount = remember(totalAmount) {
        (totalAmount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO) >= java.math.BigDecimal("20")
    }

    Box(modifier = modifier.fillMaxSize()) {
        ResponsiveScaffold(
                scrollable = false,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
            val sizes = LocalResponsiveSizes.current

            // 3-zone layout: Header (reserve space) → Content (centered) → Footer (single button)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = sizes.paddingScreen),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // HEADER ZONE: Reserved space for title (handled by AvoqadoTopBar)
                // No content needed here - title is in navigation bar

                // Center content vertically
                Spacer(modifier = Modifier.weight(1f))

                // CONTENT ZONE: Main content (centered)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(sizes.spacingMedium),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // 🧭 MERCHANT_ROUTING_RULES: notice shown when no rule matched → all accounts visible.
                    (avisoDeFalla ?: routingBannerMessage)?.let { message ->
                        val colores = MaterialTheme.colorScheme
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (avisoDeFalla != null) colores.errorContainer else colores.tertiaryContainer.copy(alpha = 0.6f))
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (avisoDeFalla != null) colores.onErrorContainer else colores.onTertiaryContainer,
                            )
                        }
                    }

                    // 🥝 KIOSK: When hideAccountSelector=true, show simplified UI (no merchant list)
                    // This is used in kiosk mode when admin has pre-configured a default merchant
                    val showSimplifiedView = (merchants.size <= 1 && !(mostrarListaConUnaCuenta && merchants.size == 1)) ||
                        hideAccountSelector || motivoSinTarjeta != null

                    if (showSimplifiedView) {
                        // ✅ SINGLE MERCHANT: Modern fintech-style payment card
                        // 2025 UI trend: Single visual unit, inline details, minimal labels

                        val hasTip = (tipAmount.toBigDecimalOrNull()?.compareTo(java.math.BigDecimal.ZERO) ?: 0) > 0

                        // Payment Card Container - subtle background groups everything
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                                .padding(horizontal = 32.dp, vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                // Hero amount - the star of the show
                                FaltaDelCobro(folio)
                                Text(
                                    text = "$${importeConDosDecimales(totalAmount)}",
                                    style = MaterialTheme.typography.displayMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                folio?.let { FolioDelCobro(it, Modifier.padding(top = 8.dp)) }

                                if (hasTip) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = "Monto: $${importeConDosDecimales(subtotalAmount)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                        )
                                        Text(
                                            text = "Propina: $${importeConDosDecimales(tipAmount)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                        )
                                    }
                                }

                                // Rating stars (if exists) - clean, no label
                                rating?.let {
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "⭐".repeat(it),
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                }
                            }
                        }
                    } else {
                        // ✅ MULTIPLE MERCHANTS: Modern fintech card selector
                        val hasTip = (tipAmount.toBigDecimalOrNull()?.compareTo(java.math.BigDecimal.ZERO) ?: 0) > 0

                        // Payment amount (same style as single merchant)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FaltaDelCobro(folio)
                            Text(
                                text = "$${importeConDosDecimales(totalAmount)}",
                                style = MaterialTheme.typography.displayMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            folio?.let { FolioDelCobro(it, Modifier.padding(top = 6.dp)) }

                            if (hasTip) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "Monto: $${importeConDosDecimales(subtotalAmount)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                    Text(
                                        text = "Propina: $${importeConDosDecimales(tipAmount)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                            }

                            rating?.let {
                                Text(
                                    text = "⭐".repeat(it),
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(24.dp))

                        // Merchant selector — adaptive layout (2026-05-19).
                        // On N62 (480x480 = 480x480dp at 160dpi) with 3+ merchants
                        // the inline list pushed Tarjeta/Efectivo/Cripto below the
                        // fold. Heuristic: collapse to a "Cambiar cuenta" button +
                        // ModalBottomSheet picker when screen height is tight AND
                        // there are too many merchants to fit inline. Threshold
                        // tuned so PAX A910S (640dp) keeps the inline list.
                        val screenHeightDp = LocalConfiguration.current.screenHeightDp
                        val useCompactPicker =
                            screenHeightDp < 700 && merchants.size > 2
                        var showMerchantSheet by remember { mutableStateOf(false) }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Cuenta de cobro",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp)
                            )

                            if (useCompactPicker) {
                                // Compact: show ONLY the selected merchant as a
                                // card + a "Cambiar" button that opens a bottom
                                // sheet with the full radio-style list.
                                currentMerchant?.let { selected ->
                                    MerchantCard(
                                        merchant = selected,
                                        isSelected = true,
                                        enabled = !merchantSwitchingLoading,
                                        onClick = { showMerchantSheet = true },
                                    )
                                }
                                OutlinedButton(
                                    onClick = { showMerchantSheet = true },
                                    enabled = !merchantSwitchingLoading,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SwapHoriz,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Cambiar cuenta (${merchants.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            } else {
                                // Inline: render all merchants as full cards.
                                merchants.forEach { merchant ->
                                    val isSelected = merchant == currentMerchant
                                    MerchantCard(
                                        merchant = merchant,
                                        isSelected = isSelected,
                                        enabled = !merchantSwitchingLoading,
                                        onClick = { if (aceptaToque()) onSelectMerchant(merchant) }
                                    )
                                }
                            }
                        }

                        if (useCompactPicker && showMerchantSheet) {
                            val sheetState = rememberModalBottomSheetState(
                                skipPartiallyExpanded = true,
                            )
                            ModalBottomSheet(
                                onDismissRequest = { showMerchantSheet = false },
                                sheetState = sheetState,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "Selecciona la cuenta",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(bottom = 8.dp),
                                    )
                                    merchants.forEach { merchant ->
                                        val isSelected = merchant == currentMerchant
                                        MerchantCard(
                                            merchant = merchant,
                                            isSelected = isSelected,
                                            enabled = !merchantSwitchingLoading,
                                            onClick = {
                                                if (aceptaToque()) onSelectMerchant(merchant)
                                                showMerchantSheet = false
                                            },
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(16.dp))
                                }
                            }
                        }
                    }
                }

                // Center content vertically
                Spacer(modifier = Modifier.weight(1f))

                // FOOTER ZONE: Payment method segmented buttons (2025 UI style)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Label
                    Text(
                        text = "Forma de pago",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )

                    // Segmented button group
                    val buttonShape = RoundedCornerShape(12.dp)
                    val cardEnabled = motivoSinTarjeta == null && !merchantSwitchingLoading && currentMerchant != null
                    val cashEnabled = !cashSwitchingLoading
                    val enabledMethodBackground = MaterialTheme.colorScheme.surfaceVariant
                    val disabledMethodBackground = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(buttonShape)
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                                shape = buttonShape
                            )
                            .padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Card payment button (left or full width if no cash option)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (cardEnabled) enabledMethodBackground
                                    else disabledMethodBackground
                                )
                                .clickable(enabled = cardEnabled) {
                                    if (availableMsiMonths.isEmpty()) {
                                        if (aceptaToque()) onStartPaymentWithMsi(null)
                                    } else {
                                        showPromotionDialog = true
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val cardTextColor = if (cardEnabled) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CreditCard,
                                    contentDescription = null,
                                    modifier = Modifier.size(10.dp),
                                    tint = cardTextColor.copy(alpha = 0.8f)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = "Tarjeta",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = cardTextColor
                                )
                            }
                        }

                        // 🥝 Only show cash button if showCashOption is true
                        // Kiosk mode = card only (self-service doesn't handle cash)
                        if (showCashOption) {
                            // Cash payment button
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (cashEnabled) enabledMethodBackground
                                        else disabledMethodBackground
                                    )
                                    .clickable(enabled = cashEnabled) {
                                        showCashConfirmationDialog = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                val cashTextColor = if (cashEnabled) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AttachMoney,
                                        contentDescription = null,
                                        modifier = Modifier.size(10.dp),
                                        tint = cashTextColor.copy(alpha = 0.8f)
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(
                                        text = "Efectivo",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = cashTextColor
                                    )
                                }
                            }
                        }

                        // 🪙 Only show crypto button if showCryptoOption is true
                        // B4Bit crypto payment integration
                        if (showCryptoOption) {
                            // Disabled look when below min amount OR switching merchant — but stays
                            // tappable below min so we can surface the explanatory dialog.
                            val cryptoLooksEnabled = motivoSinTarjeta == null && !merchantSwitchingLoading && cryptoMeetsMinAmount
                            // Crypto payment button
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (cryptoLooksEnabled) enabledMethodBackground
                                        else disabledMethodBackground
                                    )
                                    .clickable(enabled = motivoSinTarjeta == null && !merchantSwitchingLoading) {
                                        if (cryptoMeetsMinAmount) {
                                            if (aceptaToque()) onStartCryptoPayment()
                                        } else {
                                            showCryptoMinAmountDialog = true
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                val cryptoTextColor = if (cryptoLooksEnabled) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CurrencyBitcoin,
                                        contentDescription = null,
                                        modifier = Modifier.size(10.dp),
                                        tint = cryptoTextColor.copy(alpha = 0.8f)
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(
                                        text = "Cripto",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = cryptoTextColor
                                    )
                                }
                            }
                        }
                    }

                    // 💵 D2: por qué la tarjeta está en gris. Estado normal, no error: nunca en rojo.
                    motivoSinTarjeta?.let { motivo ->
                        Text(
                            text = motivo,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(sizes.spacingMedium))
                }
            }
        }

        // Loading overlay during merchant switch or fallback refresh
        if (merchantSwitchingLoading) {
            AvoqadoLoadingOverlay(
                message = merchantSwitchMessage ?: "Cambiando cuenta..."
            )
        }

        // 💵 Cash payment confirmation dialog
        if (showCashConfirmationDialog) {
            AlertDialog(
                onDismissRequest = { showCashConfirmationDialog = false },
                title = {
                    Text(
                        text = "Confirmar pago en efectivo",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column {
                        Text(
                            text = "¿Confirmas que el cliente pagará $${importeConDosDecimales(totalAmount)} en efectivo?",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        avisoAlConfirmarEfectivo(rememberConexionCompleta())?.let { aviso ->
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = aviso,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showCashConfirmationDialog = false
                            if (aceptaToque()) onStartCashPayment()
                        }
                    ) {
                        Text("Confirmar")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showCashConfirmationDialog = false }
                    ) {
                        Text("Cancelar")
                    }
                }
            )
        }

        if (showPromotionDialog) {
            AlertDialog(
                onDismissRequest = { showPromotionDialog = false },
                title = {
                    Text(
                        text = "Elige tu promoción",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PromotionOptionRow(
                            label = "Pago directo",
                            onClick = {
                                showPromotionDialog = false
                                if (aceptaToque()) onStartPaymentWithMsi(null)
                            }
                        )
                        PromotionOptionRow(
                            label = "Meses sin intereses",
                            onClick = {
                                showPromotionDialog = false
                                showMsiDialog = true
                            }
                        )
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showPromotionDialog = false }) {
                        Text("Cancelar")
                    }
                }
            )
        }

        if (showMsiDialog) {
            AlertDialog(
                onDismissRequest = { showMsiDialog = false },
                title = {
                    Text(
                        text = "Meses sin intereses",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        availableMsiMonths.forEach { months ->
                            PromotionOptionRow(
                                label = "$months MSI",
                                onClick = {
                                    showMsiDialog = false
                                    if (aceptaToque()) onStartPaymentWithMsi(months)
                                }
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showMsiDialog = false
                            showPromotionDialog = true
                        }
                    ) {
                        Text("Regresar")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showMsiDialog = false }) {
                        Text("Cancelar")
                    }
                }
            )
        }

        // 🪙 B4Bit crypto minimum amount dialog ($20 MXN)
        if (showCryptoMinAmountDialog) {
            AlertDialog(
                onDismissRequest = { showCryptoMinAmountDialog = false },
                title = {
                    Text(
                        text = "Monto insuficiente",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        text = "El monto mínimo para pagar con cripto es $20.00 MXN. Ingresa un monto mayor o usa otro método de pago.",
                        style = MaterialTheme.typography.bodyLarge
                    )
                },
                confirmButton = {
                    Button(onClick = { showCryptoMinAmountDialog = false }) {
                        Text("Entendido")
                    }
                }
            )
        }
    }
}

/** Internet y servidor, en vivo. Sólo se llama con el diálogo del efectivo a la vista. */
@Composable
private fun rememberConexionCompleta(): Boolean {
    val context = LocalContext.current
    val conexion = remember {
        EntryPointAccessors.fromApplication(context.applicationContext, AppNavigationEntryPoint::class.java).connectionStateManager()
    }
    val estado by conexion.connectionState.collectAsStateWithLifecycle()
    return estado.isFullyConnected
}

@Composable
private fun PromotionOptionRow(
    label: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Modern merchant card selector
 *
 * Design: Clean card with merchant name and checkmark indicator
 * - Selected: Primary border + checkmark + subtle background
 * - Unselected: Outline border + no checkmark
 */
@Composable
private fun MerchantCard(
    merchant: MerchantAccount,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val selectedColor = MaterialTheme.colorScheme.primary
    val unselectedColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isSelected) selectedColor.copy(alpha = 0.08f)
                else Color.Transparent
            )
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) selectedColor else unselectedColor,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Merchant info
        Column {
            Text(
                text = merchant.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isSelected) MaterialTheme.colorScheme.onSurface
                       else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "SN: ${merchant.serialNumber}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            )
        }

        // Selection indicator
        if (isSelected) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(selectedColor),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Seleccionado",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }
        } else {
            // Empty circle placeholder
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .border(
                        width = 1.5.dp,
                        color = unselectedColor,
                        shape = CircleShape
                    )
            )
        }
    }
}

// ==================== PREVIEWS ====================

@Preview(showBackground = true, backgroundColor = 0xFF1C1C1C, name = "Single Merchant")
@Composable
private fun MerchantSelectionSingleMerchantPreview() {
    val singleMerchant = MerchantAccount(
        id = "1",
        serialNumber = "2841548417",
        posId = "5729",
        displayName = "mindform",
        environment = MerchantEnvironment.PRODUCTION
    )
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        MerchantSelectionContent(
            subtotalAmount = "100.00",
            totalAmount = "115.00",
            tipAmount = "15.00",
            rating = 5,  // 5 stars = excellent rating
            merchants = listOf(singleMerchant),
            currentMerchant = singleMerchant,
            merchantSwitchingLoading = false,
            onSelectMerchant = {},
            onStartPayment = {},
            onStartCashPayment = {}
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF1C1C1C, name = "Single Merchant - No Tip/Rating")
@Composable
private fun MerchantSelectionSingleNoExtrasPreview() {
    val singleMerchant = MerchantAccount(
        id = "1",
        serialNumber = "2841548417",
        posId = "5729",
        displayName = "mindform",
        environment = MerchantEnvironment.PRODUCTION
    )
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        MerchantSelectionContent(
            subtotalAmount = "250.00",
            totalAmount = "250.00",
            tipAmount = "0",
            rating = null,
            merchants = listOf(singleMerchant),
            currentMerchant = singleMerchant,
            merchantSwitchingLoading = false,
            onSelectMerchant = {},
            onStartPayment = {},
            onStartCashPayment = {}
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF1C1C1C, name = "With Crypto Option (3 buttons)")
@Composable
private fun MerchantSelectionWithCryptoPreview() {
    val singleMerchant = MerchantAccount(
        id = "1",
        serialNumber = "2841548417",
        posId = "5729",
        displayName = "mindform",
        environment = MerchantEnvironment.PRODUCTION
    )
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        MerchantSelectionContent(
            subtotalAmount = "100.00",
            totalAmount = "115.00",
            tipAmount = "15.00",
            rating = 4,
            merchants = listOf(singleMerchant),
            currentMerchant = singleMerchant,
            merchantSwitchingLoading = false,
            onSelectMerchant = {},
            onStartPayment = {},
            onStartCashPayment = {},
            onStartCryptoPayment = {},
            showCryptoOption = true  // 🪙 Enable crypto button
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF1C1C1C, name = "Multiple Merchants (2)")
@Composable
private fun MerchantSelectionTwoMerchantsPreview() {
    val merchantA = MerchantAccount(
        id = "1",
        serialNumber = "2841548417",
        posId = "376",
        displayName = "Mindform Principal",
        environment = MerchantEnvironment.PRODUCTION
    )
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        MerchantSelectionContent(
            subtotalAmount = "100.00",
            totalAmount = "115.00",
            tipAmount = "15.00",
            rating = 4,
            merchants = listOf(
                merchantA,
                MerchantAccount(
                    id = "2",
                    serialNumber = "2841548418",
                    posId = "378",
                    displayName = "Mindform Secundaria",
                    environment = MerchantEnvironment.PRODUCTION
                )
            ),
            currentMerchant = merchantA,
            merchantSwitchingLoading = false,
            onSelectMerchant = {},
            onStartPayment = {},
            onStartCashPayment = {}
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF1C1C1C, name = "Multiple Merchants (3)")
@Composable
private fun MerchantSelectionThreeMerchantsPreview() {
    val merchantB = MerchantAccount(
        id = "2",
        serialNumber = "A28415",
        posId = "378",
        displayName = "a A28415",
        environment = MerchantEnvironment.PRODUCTION
    )
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        MerchantSelectionContent(
            subtotalAmount = "250.00",
            totalAmount = "250.00",
            tipAmount = "0",
            rating = null,
            merchants = listOf(
                MerchantAccount(
                    id = "1",
                    serialNumber = "2841548417",
                    posId = "376",
                    displayName = "Cuenta Principal",
                    environment = MerchantEnvironment.PRODUCTION
                ),
                merchantB,
                MerchantAccount(
                    id = "3",
                    serialNumber = "B94821",
                    posId = "380",
                    displayName = "Cuenta Tercera",
                    environment = MerchantEnvironment.PRODUCTION
                )
            ),
            currentMerchant = merchantB,
            merchantSwitchingLoading = false,
            onSelectMerchant = {},
            onStartPayment = {},
            onStartCashPayment = {}
        )
    }
}

/** 🧭 D3 (Nexgo): la regla dejó una sola cuenta y todavía no hay ninguna elegida → se ve la lista para tocarla. */
@Preview(
    showBackground = true, backgroundColor = 0xFF1C1C1C, widthDp = 360, heightDp = 640,
    name = "Nexgo: una cuenta permitida sin elegir",
)
@Composable
private fun MerchantSelectionUnaCuentaSinElegirPreview() {
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        MerchantSelectionContent(
            subtotalAmount = "6000.00",
            totalAmount = "6000.00",
            tipAmount = "0",
            rating = null,
            merchants = listOf(
                MerchantAccount(
                    id = "2",
                    serialNumber = "N86-002",
                    posId = "22",
                    displayName = "Cuenta B (tickets grandes)",
                    environment = MerchantEnvironment.PRODUCTION
                )
            ),
            currentMerchant = null,
            merchantSwitchingLoading = false,
            onSelectMerchant = {},
            onStartPayment = {},
            onStartCashPayment = {},
            mostrarListaConUnaCuenta = true,
        )
    }
}

/** D20: la regla de los toques de la lista de cuentas, aparte para probarla sin pantalla. */
internal object SeleccionDeCuenta {
    /**
     * Un doble toque humano cae a ~200 ms, pero dos toques nerviosos seguidos pueden caer a casi un segundo: en la N86 (4-nov) el
     * segundo cayó a 844 ms de «Reintentar» y eligió otra cuenta con 500 ms de margen. Un segundo no estorba: el cajero lo necesita
     * para leer la lista.
     */
    const val IGNORAR_TOQUES_AL_ABRIR_MS = 1_000L

    fun aceptaToque(abiertaEnMs: Long, ahoraMs: Long): Boolean = ahoraMs - abiertaEnMs >= IGNORAR_TOQUES_AL_ABRIR_MS
}
