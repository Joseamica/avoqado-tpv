package com.jaac.avoqado_tpv.features.shift.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoLoadingOverlay
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoPullToRefresh
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveScaffold
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationAction
import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationOutcome
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Shift Screen
 *
 * Full-screen shift management interface (Turnos).
 * Follows Toast/Square POS pattern with current shift card + context-aware action button.
 *
 * **Layout:**
 * ```
 * ┌─────────────────────────────────────┐
 * │ TURNOS                        [←]   │  ← Top bar
 * ├─────────────────────────────────────┤
 * │ ┌─────────────────────────────────┐ │
 * │ │ TURNO ACTUAL                    │ │
 * │ │ 🟢 Abierto - Juan Pérez         │ │  ← Current shift card
 * │ │ Inicio: 14:30                   │ │
 * │ │ Ventas: $1,250.00               │ │
 * │ │                                 │ │
 * │ │ [Cerrar Turno] ← RED BUTTON     │ │  ← Context-aware button
 * │ └─────────────────────────────────┘ │
 * │                                     │
 * │ (Future: HISTORIAL DE TURNOS)       │  ← Phase 2
 * └─────────────────────────────────────┘
 * ```
 *
 * **Usage:**
 * ```kotlin
 * ShiftScreen(
 *     onNavigateBack = { navController.popBackStack() }
 * )
 * ```
 *
 * @param onNavigateBack Callback to navigate back to previous screen
 * @param viewModel ShiftViewModel (injected by Hilt)
 */
@Composable
fun ShiftScreen(
    onNavigateBack: () -> Unit,
    viewModel: ShiftViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val cerrandoCaja by viewModel.cerrandoCaja.collectAsStateWithLifecycle()
    val canOpenShift by viewModel.canOpenShift.collectAsStateWithLifecycle()
    val canCloseShift by viewModel.canCloseShift.collectAsStateWithLifecycle()
    val isCashReconciliationEnabled by viewModel.isCashReconciliationEnabled.collectAsStateWithLifecycle()
    val localCaja by viewModel.localCaja.collectAsStateWithLifecycle()
    val localHistory by viewModel.localHistory.collectAsStateWithLifecycle()
    val localReview by viewModel.localReview.collectAsStateWithLifecycle()
    val offline by viewModel.isOffline.collectAsStateWithLifecycle()

    DisposableEffect(viewModel) {
        viewModel.onShiftScreenEntered()
        onDispose { viewModel.onShiftScreenLeft() }
    }

    // Dialog states
    var showOpenDialog by remember { mutableStateOf(false) }
    var showCloseDialog by remember { mutableStateOf(false) }
    var selectedShift by remember { mutableStateOf<Shift?>(null) }
    val requiresReconciliationAcknowledgement =
        requiresCashReconciliationAcknowledgement(state)

    // A counted/skipped result is deliberately persistent: neither the system back action nor
    // the top-bar arrow may bypass the explicit "Listo" acknowledgment. Legacy closes retain
    // their existing navigation behavior.
    BackHandler(enabled = requiresReconciliationAcknowledgement) { }

    Scaffold(
        topBar = {
            AvoqadoTopBar(
                title = "Caja",
                onNavigationClick = if (requiresReconciliationAcknowledgement) {
                    null
                } else {
                    onNavigateBack
                }
            )
        }
    ) { paddingValues ->
        ResponsiveScaffold(
            scrollable = false,  // Pull-to-refresh handles scrolling
            modifier = Modifier.padding(paddingValues)
        ) {
            AvoqadoPullToRefresh(
                isRefreshing = isRefreshing,
                onRefresh = { viewModel.refresh() },
                enabled = isShiftPullToRefreshEnabled(state)
            ) {
                val caja = localCaja
                if (caja != null && (state is ShiftState.ShiftActive || state is ShiftState.ShiftClosed || state is ShiftState.NoActiveShift)) {
                    LocalCajaContent(caja, offline, canCloseShift, canOpenShift, requiresReconciliationAcknowledgement,
                        onClose = { viewModel.pedirCerrarCaja { showCloseDialog = true } }, onOpen = { showOpenDialog = true },
                        onDone = viewModel::acknowledgeClosedShift, onAdopt = viewModel::adoptRemoteCaja,
                        onReview = viewModel::reviewLocalCaja, onHistory = viewModel::loadLocalHistory, history = localHistory,
                        zona = viewModel.zonaDelNegocio,
                        financialShift = (state as? ShiftState.ShiftActive)?.shift?.takeIf { it.hasKnownFinancialTotals() })
                } else when (val currentState = state) {
                is ShiftState.Loading -> {
                    AvoqadoLoadingOverlay(message = textoDelCargando(cerrandoCaja))
                }

                is ShiftState.ShiftActive -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        ActiveShiftContent(
                            shift = currentState.shift,
                            zona = viewModel.zonaDelNegocio,
                            onCloseShift = { viewModel.pedirCerrarCaja { showCloseDialog = true } },
                            canCloseShift = canCloseShift
                        )

                        if (currentState.shiftHistory.isNotEmpty()) {
                            ShiftHistoryList(
                                shifts = currentState.shiftHistory,
                                zona = viewModel.zonaDelNegocio,
                                onShiftClick = { shift -> selectedShift = shift }
                            )
                        }
                    }
                }

                is ShiftState.NoActiveShift -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        NoActiveShiftContent(
                            onOpenShift = { showOpenDialog = true },
                            canOpenShift = canOpenShift
                        )

                        if (currentState.shiftHistory.isNotEmpty()) {
                            ShiftHistoryList(
                                shifts = currentState.shiftHistory,
                                zona = viewModel.zonaDelNegocio,
                                onShiftClick = { shift -> selectedShift = shift }
                            )
                        }
                    }
                }

                is ShiftState.ShiftClosed -> {
                    ShiftClosedContent(
                        shift = currentState.shift,
                        reconciliationAction = currentState.reconciliationAction,
                        zonaDelNegocio = viewModel.zonaDelNegocio,
                        onDone = viewModel::acknowledgeClosedShift
                    )
                }

                is ShiftState.CloseBlockedByRefunds -> {
                    CloseBlockedByRefundsContent(
                        refunds = currentState.refunds,
                        onAcknowledge = { viewModel.acknowledgeRefund(it) },
                        onBack = { viewModel.loadCurrentShift() },
                    )
                }

                is ShiftState.CloseBlockedByPayments -> {
                    val context = LocalContext.current
                    CloseBlockedByPaymentsContent(
                        page = currentState.page,
                        busy = currentState.busy,
                        error = currentState.error,
                        onAcknowledge = viewModel::acknowledgePayment,
                        onPage = viewModel::loadPaymentPage,
                        onRetry = {
                            viewModel.reintentarPagos(
                                pedirPasada = { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(context) },
                                despues = { viewModel.loadPaymentPage(currentState.page?.offset ?: 0) },
                            )
                        },
                        onBack = viewModel::loadCurrentShift,
                    )
                }

                is ShiftState.Error -> {
                    if (currentState.sePuedeAbrirAqui(offline)) NoActiveShiftContent(
                        onOpenShift = { showOpenDialog = true },
                        canOpenShift = canOpenShift,
                        unknownRemoteState = true
                    ) else ErrorContent(
                        message = currentState.message,
                        onRetry = { viewModel.retry() }
                    )
                }

                is ShiftState.Idle -> {
                    // Initial state - loading will happen automatically
                }
                }
            }
        }

        // Dialogs
        localReview?.let { review ->
            val context = LocalContext.current
            val avisoDeLaApertura by viewModel.avisoDeLaApertura.collectAsStateWithLifecycle()
            LocalCajaReviewDialog(review, avisoDeLaApertura, viewModel::dismissLocalReview,
                onPage = { viewModel.reviewLocalCaja(review.sessionId, it) },
                onCash = viewModel::acknowledgeLocalCash, onCrypto = viewModel::queryLocalCrypto,
                onRefundSeen = viewModel::acknowledgeLocalRefund,
                onRetry = {
                    viewModel.reintentarPagos(pedirPasada = { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(context) })
                    // En el mismo toque, no después: si cierran la ventana mientras se guarda, no se vuelve a abrir (Codex r1 #4).
                    viewModel.reviewLocalCaja(review.sessionId, review.page?.offset ?: 0, enviar = true)
                })
        }
        if (showOpenDialog) {
            OpenShiftDialog(
                onDismiss = { showOpenDialog = false },
                onConfirm = { startingCash ->
                    viewModel.openShift(startingCash)
                    showOpenDialog = false
                }
            )
        }

        if (showCloseDialog && state is ShiftState.ShiftActive) {
            CloseShiftDialog(
                shift = (state as ShiftState.ShiftActive).shift,
                onDismiss = { showCloseDialog = false },
                onConfirm = {
                    viewModel.closeShift()
                    showCloseDialog = false
                },
                cashReconciliationEnabled = isCashReconciliationEnabled,
                onCounted = { countedCash ->
                    viewModel.closeShift(
                        reconciliationAction = CashReconciliationAction.COUNTED,
                        countedCash = countedCash
                    )
                    showCloseDialog = false
                },
                onSkipped = {
                    viewModel.closeShift(reconciliationAction = CashReconciliationAction.SKIPPED)
                    showCloseDialog = false
                },
                aperturaRechazada = localCaja?.aperturaRechazada == true,
            )
        }

        // Shift detail dialog
        selectedShift?.let { shift ->
            ShiftDetailDialog(
                shift = shift,
                zona = viewModel.zonaDelNegocio,
                onDismiss = { selectedShift = null }
            )
        }
    }
}

/**
 * Active Shift Content
 *
 * Displays current active shift with close button.
 */
@Composable
private fun ActiveShiftContent(
    shift: Shift,
    zona: ZoneId,
    onCloseShift: () -> Unit,
    canCloseShift: Boolean = true
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Section title
        Spacer(modifier = Modifier.height(1.dp))
        Text(
            text = "CAJA",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )

        // Current shift card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                // Status row
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Caja abierta",
                        tint = MaterialTheme.colorScheme.tertiary,  // ✅ Verde Avoqado del theme
                        modifier = Modifier.size(24.dp)
                    )

                    Text(
                        text = if (shift.status == ShiftStatus.CLOSING) "Caja cerrándose" else
                            if (shift.status == ShiftStatus.CLOSED) "Caja cerrada" else
                            if (shift.financialTotalsKnown == false && shift.localShiftSessionId == null) "Última caja abierta conocida" else
                            "Caja abierta" + shift.staffName.takeIf { it.isNotBlank() && it != "Unknown" }?.let { " · $it" }.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Shift details
                ShiftDetailRow(label = "Inicio", value = formatTime(shift.startTime, zona))
                ShiftDetailRow(label = "Duración", value = formatDuration(shift.durationMinutes))
                val financialLines = shift.financialDisplayLines()
                if (financialLines != null) financialLines.forEach { (label, value) ->
                    ShiftDetailRow(label = label, value = value, highlight = label == "Ventas")
                } else Text("Importes pendientes de confirmar con el servidor")

                Spacer(modifier = Modifier.height(20.dp))

                // Close shift button
                Button(
                    onClick = onCloseShift,
                    modifier = Modifier.fillMaxWidth(),
                    // Permisos 4d-3: sin la casilla se ve igual y pide el PIN de un gerente (como Square).
                    enabled = shift.status == ShiftStatus.OPEN,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error  // ✅ Rojo del theme
                    )
                ) {
                    Text("Cerrar caja", style = MaterialTheme.typography.bodyLarge)
                }

                if (!canCloseShift) {
                    Text(
                        text = "Para cerrarla, un gerente pone su PIN",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

/**
 * No Active Shift Content
 *
 * Displays empty state with open shift button.
 */
@Composable
private fun NoActiveShiftContent(
    onOpenShift: () -> Unit,
    canOpenShift: Boolean = true,
    unknownRemoteState: Boolean = false
) {
    val title = if (unknownRemoteState) "Sin caja guardada" else "Caja cerrada"
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = if (unknownRemoteState) Icons.Default.Info else Icons.Default.Error,
                    contentDescription = title,
                    tint = if (unknownRemoteState) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(48.dp)
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = if (unknownRemoteState) "Sin conexión: no sabemos qué caja muestran otros aparatos. Una apertura en este aparato se enviará después."
                        else "Abre la caja para comenzar a registrar ventas",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(24.dp))

                // D24: sin permiso no queda en gris: pide el PIN de un cajero o gerente.
                Button(
                    onClick = onOpenShift,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tertiary  // ✅ Verde Avoqado
                    )
                ) {
                    Text("Abrir caja", style = MaterialTheme.typography.bodyLarge)
                }

                if (!canOpenShift) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = TEXTO_PIN_PARA_ABRIR,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

internal fun requiresCashReconciliationAcknowledgement(state: ShiftState): Boolean =
    state is ShiftState.ShiftClosed && state.reconciliationAction != null

internal fun textoDelCargando(cerrandoCaja: Boolean): String =
    if (cerrandoCaja) "Cerrando la caja..." else "Cargando caja..."

internal fun isShiftPullToRefreshEnabled(state: ShiftState): Boolean =
    state !is ShiftState.Loading && !requiresCashReconciliationAcknowledgement(state)

/**
 * Shift Closed Content
 *
 * Shows closed shift summary (temporary state).
 */
@Composable
private fun ShiftClosedContent(
    shift: Shift,
    reconciliationAction: CashReconciliationAction? = null,
    /** Zona del NEGOCIO para las horas del cajón (nunca la del aparato). */
    zonaDelNegocio: java.time.ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO,
    onDone: () -> Unit = {}
) {
    if (!shift.hasKnownFinancialTotals()) {
        Column(Modifier.padding(16.dp)) {
            Text("Cierre guardado en este aparato")
            Text("Pendiente de confirmación. No es un corte definitivo.")
            Button(onClick = onDone) { Text("Listo") }
        }
        return
    }
    if (reconciliationAction != null) {
        CashReconciliationClosedContent(
            shift = shift,
            action = reconciliationAction,
            zonaDelNegocio = zonaDelNegocio,
            onDone = onDone
        )
        return
    }

    LegacyShiftClosedContent(shift)
}

/** Existing two-second close confirmation, retained unchanged for venues without the feature. */
@Composable
private fun LegacyShiftClosedContent(shift: Shift) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.tertiaryContainer  // ✅ Verde claro del theme
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Caja cerrada",
                    tint = MaterialTheme.colorScheme.tertiary,  // ✅ Verde Avoqado
                    modifier = Modifier.size(64.dp)
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "Caja cerrada",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Ventas: ${CurrencyFormatter.format(shift.totalSales)}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.tertiary  // ✅ Verde Avoqado
                )

                Text(
                    text = "Productos: ${shift.totalProductsSold}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
            }
        }
    }
}

/** Persistent result for an explicit COUNTED or SKIPPED close attempt. */
@Composable
private fun CashReconciliationClosedContent(
    shift: Shift,
    action: CashReconciliationAction,
    /** Zona del NEGOCIO para pintar las horas del cajón — nunca la del aparato. */
    zonaDelNegocio: java.time.ZoneId,
    onDone: () -> Unit
) {
    val result = shift.reconciliation
    val difference = result?.cashDifference
    val countedCash = result?.cashDeclared ?: shift.cashDeclared
    val wasApplied = result?.outcome == CashReconciliationOutcome.APPLIED

    val title: String
    val description: String
    val statusColor: Color
    val showDifference: Boolean

    when {
        action == CashReconciliationAction.SKIPPED -> {
            title = "Caja cerrada sin conteo"
            description = if (result?.outcome == CashReconciliationOutcome.SKIPPED) {
                "La caja quedó cerrada y no se registró un conteo."
            } else {
                "La caja quedó cerrada; no se recibió un resultado de conciliación."
            }
            statusColor = MaterialTheme.avoqadoColors.statusWarning
            showDifference = false
        }

        wasApplied && difference != null && difference.compareTo(BigDecimal.ZERO) == 0 -> {
            title = "Sin diferencia"
            description = "El efectivo contado coincide con el efectivo esperado."
            statusColor = MaterialTheme.avoqadoColors.statusSuccess
            showDifference = true
        }

        wasApplied && difference != null && difference.signum() < 0 -> {
            title = "Faltante"
            description = "La caja quedó por debajo del efectivo esperado."
            statusColor = MaterialTheme.avoqadoColors.statusError
            showDifference = true
        }

        wasApplied && difference != null -> {
            title = "Sobrante"
            description = "La caja quedó por encima del efectivo esperado."
            statusColor = MaterialTheme.avoqadoColors.statusWarning
            showDifference = true
        }

        else -> {
            title = "Caja cerrada"
            description = "La conciliación no está disponible. Revisa el corte de caja en el historial."
            statusColor = MaterialTheme.avoqadoColors.statusWarning
            showDifference = false
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = statusColor.copy(alpha = 0.12f)),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = if (title == "Sin diferencia") {
                            Icons.Default.CheckCircle
                        } else {
                            Icons.Default.Error
                        },
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(56.dp)
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    if (action == CashReconciliationAction.COUNTED && countedCash != null) {
                        Spacer(modifier = Modifier.height(20.dp))
                        ShiftDetailRow(
                            label = "Efectivo contado",
                            value = CurrencyFormatter.format(countedCash)
                        )
                    }

                    if (showDifference && difference != null) {
                        ShiftDetailRow(
                            label = "Diferencia",
                            value = CurrencyFormatter.format(difference.abs()),
                            highlight = true,
                            valueColor = statusColor
                        )
                    }

                    // Fase 5 de la unificación de caja: la PAX LEE el cajón físico (el mismo que
                    // alimenta Android y el dashboard). Si el server lo manda, se enseña junto a la
                    // conciliación propia: son las dos verdades del mismo dinero, lado a lado.
                    result?.cashDrawer?.let { drawer ->
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Cajón físico (Android / iPad)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        // De qué cajón es el número: aparato y horario (P1 Codex 27-ago).
                        val procedencia = listOfNotNull(
                            drawer.deviceName?.takeIf { it.isNotBlank() },
                            drawer.openedAt?.let { "abierto ${formatDrawerTime(it, zonaDelNegocio)}" },
                            when (drawer.status) { "OPEN" -> "sigue abierto"; "CLOSED" -> drawer.closedAt?.let { "cerrado ${formatDrawerTime(it, zonaDelNegocio)}" }; else -> null }
                        ).joinToString(" · ")
                        if (procedencia.isNotEmpty()) {
                            Text(
                                text = procedencia,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        ShiftDetailRow(label = "Esperado en el cajón", value = CurrencyFormatter.format(drawer.expectedAmount))
                        ShiftDetailRow(
                            label = "Contado en el cajón",
                            value = if (drawer.counted && drawer.actualAmount != null) CurrencyFormatter.format(drawer.actualAmount) else "Sin conteo"
                        )
                        drawer.overShort?.let { os ->
                            val sign = os.signum()
                            ShiftDetailRow(
                                label = when { sign < 0 -> "Faltante en el cajón"; sign > 0 -> "Sobrante en el cajón"; else -> "Cajón cuadrado" },
                                value = CurrencyFormatter.format(os.abs()),
                                highlight = true,
                                valueColor = when { sign < 0 -> MaterialTheme.avoqadoColors.statusError; sign > 0 -> MaterialTheme.avoqadoColors.statusWarning; else -> MaterialTheme.avoqadoColors.statusSuccess }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    Button(
                        onClick = onDone,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(28.dp)
                    ) {
                        Text("Listo", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/**
 * Error Content
 *
 * Shows error message with retry button.
 */
@Composable
private fun ErrorContent(
    message: String,
    onRetry: () -> Unit
) {
    // 🩹 Center when short, scroll when a long error message pushes the button off-screen.
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
    ) {
        val minContentHeight = maxHeight
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minContentHeight)
                .padding(32.dp)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(16.dp))

            Button(onClick = onRetry) {
                Text("Reintentar")
            }
        }
    }
}

/**
 * Shift History List
 *
 * Displays list of closed shifts (Square/Toast POS pattern).
 * Scrollable list to view multiple shifts.
 */
@Composable
private fun ShiftHistoryList(
    shifts: List<Shift>,
    zona: ZoneId,
    onShiftClick: (Shift) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Section title
        Text(
            text = "CORTES DE CAJA",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )

        // Scrollable history cards with max height
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .height(400.dp),  // Max height to make it scrollable
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(shifts) { shift ->
                ShiftHistoryCard(
                    shift = shift,
                    zona = zona,
                    onClick = { onShiftClick(shift) }
                )
            }
        }
    }
}

/**
 * Shift History Card
 *
 * Individual card for a closed shift in the history list.
 */
@Composable
private fun ShiftHistoryCard(
    shift: Shift,
    zona: ZoneId,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            // Header row: Date and staff
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatDate(shift.startTime, zona),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Text(
                    text = shift.staffName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Metrics row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Duration
                Column {
                    Text(
                        text = "Duración",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Text(
                        text = formatDurationForHistory(shift.durationMinutes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                // Sales
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "Ventas",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Text(
                        text = CurrencyFormatter.format(shift.totalSales),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.avoqadoColors.statusSuccess
                    )
                }

                // Products
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "Productos",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Text(
                        text = "${shift.totalProductsSold}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            shift.cashDifference?.let { difference ->
                val differenceColor = when (difference.signum()) {
                    -1 -> MaterialTheme.avoqadoColors.statusError
                    0 -> MaterialTheme.avoqadoColors.statusSuccess
                    else -> MaterialTheme.avoqadoColors.statusWarning
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = cashDifferenceLabel(difference),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = differenceColor
                    )
                    Text(
                        text = CurrencyFormatter.format(difference.abs()),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = differenceColor
                    )
                }
            }
        }
    }
}

private fun cashDifferenceLabel(difference: BigDecimal): String = when (difference.signum()) {
    -1 -> "Faltante"
    0 -> "Sin diferencia"
    else -> "Sobrante"
}

/**
 * Shift Detail Row
 *
 * Reusable row for displaying shift information.
 */
@Composable
private fun ShiftDetailRow(
    label: String,
    value: String,
    highlight: Boolean = false,
    valueColor: Color? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
        )

        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (highlight) FontWeight.Bold else FontWeight.Normal
            ),
            color = valueColor
                ?: if (highlight) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * Format time from ISO 8601 to HH:mm
 */
private fun formatTime(isoTime: String, zoneId: ZoneId): String {
    return try {
        val instant = Instant.parse(isoTime)
        val localTime = instant.atZone(zoneId).toLocalTime()
        DateTimeFormatter.ofPattern("HH:mm").format(localTime)
    } catch (e: Exception) {
        "N/A"
    }
}

/**
 * Format duration in minutes to readable string
 *
 * Used for active shifts - shows "Iniciando..." for shifts just started.
 */
private fun formatDuration(minutes: Int?): String {
    if (minutes == null || minutes == 0) return "Iniciando..."

    val hours = minutes / 60
    val mins = minutes % 60

    return when {
        hours > 0 && mins > 0 -> "${hours}h ${mins}m"
        hours > 0 -> "${hours}h"
        else -> "${mins}m"
    }
}

/**
 * Format duration for shift history (closed shifts)
 *
 * Unlike active shifts, closed shifts should NEVER show "Iniciando...".
 * If duration is invalid/missing, show "N/A" instead.
 */
private fun formatDurationForHistory(minutes: Int?): String {
    // For closed shifts, null/0 duration = data quality issue, not "starting"
    if (minutes == null || minutes <= 0) return "N/A"

    val hours = minutes / 60
    val mins = minutes % 60

    return when {
        hours > 0 && mins > 0 -> "${hours}h ${mins}m"
        hours > 0 -> "${hours}h"
        else -> "${mins}m"
    }
}

/**
 * Format date from ISO 8601 to "dd MMM, HH:mm"
 */
internal fun formatDate(isoTime: String, zoneId: ZoneId): String {
    return try {
        val instant = Instant.parse(isoTime)
        val dateTime = instant.atZone(zoneId)
        DateTimeFormatter.ofPattern("dd MMM, HH:mm").format(dateTime)
    } catch (e: Exception) {
        "N/A"
    }
}

/**
 * Shift Detail Dialog
 *
 * Shows complete information for a selected shift from history.
 * Displays payment breakdown, products sold, and duration.
 */
@Composable
private fun ShiftDetailDialog(
    shift: Shift,
    zona: ZoneId,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = "Detalle del corte de caja",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = formatDate(shift.startTime, zona),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Staff info
                ShiftDetailRow(label = "Personal", value = shift.staffName)

                // Duration
                ShiftDetailRow(
                    label = "Duración",
                    value = formatDurationForHistory(shift.durationMinutes)
                )

                // Divider between Duration and VENTAS
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                )

                // Sales summary
                Text(
                    text = "VENTAS",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )

                ShiftDetailRow(
                    label = "Total Ventas",
                    value = CurrencyFormatter.format(shift.totalSales),
                    highlight = true
                )

                // Divider between Total Ventas and Productos Vendidos
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                )

                ShiftDetailRow(label = "Productos Vendidos", value = "${shift.totalProductsSold}")
                ShiftDetailRow(label = "Órdenes", value = "${shift.totalOrders}")
                ShiftDetailRow(label = "Propinas", value = CurrencyFormatter.format(shift.totalTips))

                // Divider between Propinas and MÉTODOS DE PAGO
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                )

                // Payment breakdown
                Text(
                    text = "FORMAS DE PAGO",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )

                ShiftDetailRow(label = "Efectivo", value = CurrencyFormatter.format(shift.totalCashPayments))
                ShiftDetailRow(label = "Tarjeta", value = CurrencyFormatter.format(shift.totalCardPayments))
                ShiftDetailRow(label = "Vales", value = CurrencyFormatter.format(shift.totalVoucherPayments))
                ShiftDetailRow(label = "Otros", value = CurrencyFormatter.format(shift.totalOtherPayments))

                // Divider before EFECTIVO EN CAJA
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                )

                // Cash drawer
                Text(
                    text = "EFECTIVO EN CAJA",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )

                ShiftDetailRow(label = "Inicial", value = CurrencyFormatter.format(shift.startingCash))
                ShiftDetailRow(
                    label = "Final",
                    value = shift.endingCash?.let { CurrencyFormatter.format(it) } ?: "N/A"
                )

                if (shift.cashDeclared != null || shift.cashDifference != null) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                    )

                    Text(
                        text = "CONCILIACIÓN DE CAJA",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )

                    shift.cashDeclared?.let { cashDeclared ->
                        ShiftDetailRow(
                            label = "Efectivo contado",
                            value = CurrencyFormatter.format(cashDeclared)
                        )
                    }

                    shift.cashDifference?.let { difference ->
                        val differenceColor = when (difference.signum()) {
                            -1 -> MaterialTheme.avoqadoColors.statusError
                            0 -> MaterialTheme.avoqadoColors.statusSuccess
                            else -> MaterialTheme.avoqadoColors.statusWarning
                        }
                        ShiftDetailRow(
                            label = cashDifferenceLabel(difference),
                            value = CurrencyFormatter.format(difference.abs()),
                            highlight = true,
                            valueColor = differenceColor
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cerrar")
            }
        }
    )
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true)
@Composable
private fun ShiftScreenActivePreview() {
    AvoqadoTheme {
        ActiveShiftContent(
            zona = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO,
            shift = Shift(
                id = "shift-123",
                venueId = "venue-1",
                staffId = "staff-1",
                staffName = "Juan Pérez",
                startTime = "2025-01-15T14:30:00Z",
                endTime = null,
                status = ShiftStatus.OPEN,
                startingCash = BigDecimal("500.00"),
                endingCash = null,
                totalSales = BigDecimal("1250.50"),
                totalTips = BigDecimal("125.00"),
                totalOrders = 15,
                totalCashPayments = BigDecimal("600.00"),
                totalCardPayments = BigDecimal("650.50"),
                totalVoucherPayments = BigDecimal("0.00"),
                totalOtherPayments = BigDecimal("0.00"),
                totalProductsSold = 23,
                durationMinutes = 150
            ),
            onCloseShift = {}
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ShiftScreenNoActivePreview() {
    AvoqadoTheme {
        NoActiveShiftContent(
            onOpenShift = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun ShiftDetailDialogPreview() {
    AvoqadoTheme {
        ShiftDetailDialog(
            zona = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO,
            shift = Shift(
                id = "shift-456",
                venueId = "venue-1",
                staffId = "staff-1",
                staffName = "María González",
                startTime = "2025-01-15T09:00:00Z",
                endTime = "2025-01-15T17:30:00Z",
                status = ShiftStatus.CLOSED,
                startingCash = BigDecimal("1000.00"),
                endingCash = BigDecimal("1450.00"),
                totalSales = BigDecimal("2850.75"),
                totalTips = BigDecimal("285.00"),
                totalOrders = 28,
                totalCashPayments = BigDecimal("1200.00"),
                totalCardPayments = BigDecimal("1450.75"),
                totalVoucherPayments = BigDecimal("150.00"),
                totalOtherPayments = BigDecimal("50.00"),
                totalProductsSold = 45,
                durationMinutes = 510  // 8h 30m
            ),
            onDismiss = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "PAX A910S — caja cuadrada")
@Composable
private fun CashReconciliationResultPreview() {
    AvoqadoTheme {
        ShiftClosedContent(
            shift = Shift(
                id = "shift-result",
                venueId = "venue-1",
                staffId = "staff-1",
                staffName = "María González",
                startTime = "2025-01-15T09:00:00Z",
                endTime = "2025-01-15T17:30:00Z",
                status = ShiftStatus.CLOSED,
                startingCash = BigDecimal("1000.00"),
                endingCash = BigDecimal("4200.00"),
                totalSales = BigDecimal("3900.00"),
                totalTips = BigDecimal("250.00"),
                totalOrders = 28,
                totalCashPayments = BigDecimal("3200.00"),
                totalCardPayments = BigDecimal("700.00"),
                totalVoucherPayments = BigDecimal.ZERO,
                totalOtherPayments = BigDecimal.ZERO,
                totalProductsSold = 45,
                durationMinutes = 510,
                cashDeclared = BigDecimal("4200.00"),
                cashDifference = BigDecimal("0.00"),
                reconciliation = com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationResult(
                    outcome = CashReconciliationOutcome.APPLIED,
                    cashDeclared = BigDecimal("4200.00"),
                    cashDifference = BigDecimal("0.00")
                )
            ),
            reconciliationAction = CashReconciliationAction.COUNTED,
            onDone = {}
        )
    }
}

/** "2026-08-27T21:29:08.326Z" → "21:29" en la zona del aparato; si no se puede leer, se devuelve tal cual. */
/**
 * Hora del cajón EN LA ZONA DEL NEGOCIO. 🔴 Nunca `ZoneId.systemDefault()`: una PAX configurada en otra
 * zona que su venue pintaría el horario del cajón corrido (P3 de Codex; lo notó el founder el 28-ago
 * viendo las horas). Ver `core/util/VenueTimeZone` y la regla de horas del workspace.
 */
private fun formatDrawerTime(iso: String, zona: java.time.ZoneId): String = try {
    val instant = java.time.Instant.parse(iso)
    java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(zona).format(instant)
} catch (_: Exception) { iso }
