package com.jaac.avoqado_tpv.features.payments.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoLoadingOverlay
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoPullToRefresh
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.components.LocalResponsiveSizes
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveScaffold
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.payment.domain.processor.RefundLocation
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import com.jaac.avoqado_tpv.features.payments.domain.models.StaffSummary
import com.jaac.avoqado_tpv.features.payments.presentation.components.CardBrandIcon
import com.jaac.avoqado_tpv.features.payments.presentation.components.PaymentDetailBottomSheet
import com.jaac.avoqado_tpv.features.payment.domain.model.OrderNumberFormatter
import com.jaac.avoqado_tpv.features.refund.presentation.ImportePedido
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId

/**
 * Payments Screen
 *
 * Displays payment history with pagination and filtering.
 *
 * Pattern: Toast POS + Square Terminal
 * - Paginated list with "Load More" button
 * - Date range filter
 * - Payment method filter
 * - Pull-to-refresh support
 */
@Composable
fun PaymentsScreen(
    modifier: Modifier = Modifier,
    viewModel: PaymentsViewModel = hiltViewModel(),
    refreshAfterRefund: Boolean = false,
    onRefundRefreshConsumed: () -> Unit = {},
    /**
     * Optional deep-link: if non-null, the screen will open the detail
     * bottom sheet for this payment ID as soon as the list finishes
     * loading. Used by the post-payment success screen so the operator
     * lands directly on the just-made payment. One-shot — consumed on
     * first match.
     */
    autoOpenPaymentId: String? = null,
    /** Quién la pidió esta vez: la caja puede volver a pedir el MISMO pago, y entonces se abre otra vez. */
    autoOpenSolicitud: String? = null,
    /** Cuánto eligió la caja; null = todo lo que queda. */
    autoOpenImporte: ImportePedido? = null,
    /** ¿«Pagos» sigue enfrente? El pago se busca en el SERVIDOR, y mientras tanto pudieron abrir otra pantalla encima. */
    sigueAlFrente: () -> Boolean = { true },
    /** Sólo si lo pidió la caja: motivo null = el pago quedó enfrente, con [abrioCon] centavos por reembolsar; si no, por qué. */
    onRespuestaALaCaja: (solicitud: String, motivo: String?, abrioCon: Long?) -> Unit = { _, _, _ -> },
    onBack: () -> Unit = {},
    onNavigateToRefund: (Payment, ImportePedido?) -> Unit = { _, _ -> },
    /** D20: «Por revisar», debajo de la barra de arriba, para que se vea aunque el historial no cargue sin red. */
    encabezado: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // 📒 Leído aquí para que el detalle se recomponga cuando la libreta conteste (devolución por confirmar tras el corte).
    val devolucionesPorConfirmar by viewModel.devolucionesPorConfirmar.collectAsStateWithLifecycle()
    val filterDateRange by viewModel.filterDateRange.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()

    // Print mode states
    val isPrintMode by viewModel.isPrintMode.collectAsStateWithLifecycle()
    val selectedPaymentsForPrint by viewModel.selectedPaymentsForPrint.collectAsStateWithLifecycle()
    val showPrintDialog by viewModel.showPrintDialog.collectAsStateWithLifecycle()
    val imprimiendo by viewModel.imprimiendo.collectAsStateWithLifecycle()
    val deteniendo by viewModel.deteniendo.collectAsStateWithLifecycle()
    val avisoDeImpresion by viewModel.avisoDeImpresion.collectAsStateWithLifecycle()

    // Payment detail states (for bottom sheet + refund)
    val showPaymentDetailSheet by viewModel.showPaymentDetailSheet.collectAsStateWithLifecycle()
    val selectedPaymentForDetail by viewModel.selectedPaymentForDetail.collectAsStateWithLifecycle()
    val canProcessRefund by viewModel.canProcessRefund.collectAsStateWithLifecycle()
    val paymentForRefund by viewModel.paymentForRefund.collectAsStateWithLifecycle()

    // Handle refund navigation
    LaunchedEffect(paymentForRefund) {
        paymentForRefund?.let { payment ->
            onNavigateToRefund(payment, viewModel.importeDeLaCaja(payment))
            viewModel.clearRefundNavigation()
        }
    }

    // Auto-refresh after returning from refund
    LaunchedEffect(refreshAfterRefund) {
        if (refreshAfterRefund) {
            viewModel.refresh()
            onRefundRefreshConsumed()
        }
    }

    // Deep-link: auto-open detail bottom sheet for a specific payment
    // once the list loads (used by AngelPay success → "Ver en Pagos").
    // Guarded by `autoOpenedKey` so we only fire ONCE per nav arg — if the
    // user dismisses the sheet, it won't re-open on subsequent recomposes.
    // Guardable: al volver de la devolución la pantalla se arma de nuevo, y con `remember` la hoja se reabría con el pago sin devolver.
    var autoOpenedKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state, autoOpenPaymentId, autoOpenSolicitud) {
        val pid = autoOpenPaymentId ?: return@LaunchedEffect
        val estaVez = "$pid|${autoOpenSolicitud.orEmpty()}"
        if (autoOpenedKey == estaVez) return@LaunchedEffect
        // Si la lista no cargó, «Ver en Pagos» espera a «Reintentar»; a la caja se le contesta de una vez.
        if (state is PaymentsState.Loading || state is PaymentsState.Error && autoOpenSolicitud == null) return@LaunchedEffect
        autoOpenedKey = estaVez
        viewModel.abrirPorId(pid, deLaCaja = autoOpenSolicitud != null, pedido = autoOpenImporte, sigueAlFrente = sigueAlFrente) { motivo ->
            // Con cuánto abrió, también si es todo lo que queda: sólo así la caja sabe que lo tiene enfrente.
            if (autoOpenSolicitud != null) onRespuestaALaCaja(
                autoOpenSolicitud, motivo,
                autoOpenImporte?.centavos ?: viewModel.selectedPaymentForDetail.value?.getRefundableAmount()?.movePointRight(2)?.toLong(),
            )
            // «Ver en Pagos» que no lo encontró: se abre cuando aparezca en la lista, como siempre.
            else if (!viewModel.showPaymentDetailSheet.value && sigueAlFrente()) autoOpenedKey = null
        }
    }

    var showFilterDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = { Column {
            AvoqadoTopBar(
                title = "Historial de Pagos",
                titleStyle = MaterialTheme.typography.titleMedium,
                onNavigationClick = onBack,
                actions = {
                    // Print mode toggle
                    if (isPrintMode) {
                        TextButton(onClick = { viewModel.togglePrintMode(false) }) {
                            Text("Cancelar")
                        }
                    } else {
                        IconButton(onClick = { viewModel.togglePrintMode(true) }) {
                            Icon(
                                imageVector = Icons.Default.Print,
                                contentDescription = "Seleccionar para imprimir",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    // Filter button (only when not in print mode)
                    if (!isPrintMode) {
                        IconButton(onClick = { showFilterDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.FilterList,
                                contentDescription = "Filtros",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            )
            encabezado()
        } },
        // FAB for printing when payments selected
        floatingActionButton = {
            if (isPrintMode && selectedPaymentsForPrint.isNotEmpty()) {
                FloatingActionButton(
                    onClick = { viewModel.showPrintDialog() },
                    modifier = Modifier.padding(16.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Print,
                            contentDescription = null
                        )
                        Text("${selectedPaymentsForPrint.size}")
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        when (val currentState = state) {
            is PaymentsState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues),
                    contentAlignment = Alignment.Center
                ) {
                    AvoqadoLoadingOverlay(message = "Cargando pagos...")
                }
            }

            is PaymentsState.Success -> {
                PaymentsContent(
                    modifier = Modifier.padding(top = paddingValues.calculateTopPadding()),
                    payments = currentState.payments,
                    venueZoneId = viewModel.venueZoneId,
                    hasMore = currentState.hasMore,
                    currentPage = currentState.currentPage,
                    totalPages = currentState.totalPages,
                    totalCount = currentState.totalCount,
                    dateRangeLabel = filterDateRange.label,
                    isRefreshing = isRefreshing,
                    isPrintMode = isPrintMode,
                    selectedPaymentIds = selectedPaymentsForPrint,
                    refundLocationFor = viewModel::getRefundLocation,
                    processorFor = viewModel::getPaymentProcessor,
                    onPaymentClick = { payment ->
                        if (isPrintMode) {
                            viewModel.togglePaymentSelection(payment)
                        } else {
                            // Show payment detail bottom sheet
                            viewModel.showPaymentDetail(payment)
                        }
                    },
                    onLoadMore = { viewModel.loadMore() },
                    onRefresh = { viewModel.refresh() }
                )
            }

            is PaymentsState.LoadingMore -> {
                PaymentsContent(
                    modifier = Modifier.padding(top = paddingValues.calculateTopPadding()),
                    payments = currentState.payments,
                    venueZoneId = viewModel.venueZoneId,
                    hasMore = true,
                    currentPage = currentState.currentPage,
                    totalPages = currentState.totalPages,
                    totalCount = currentState.totalCount,
                    dateRangeLabel = filterDateRange.label,
                    isLoadingMore = true,
                    isRefreshing = isRefreshing,
                    isPrintMode = isPrintMode,
                    selectedPaymentIds = selectedPaymentsForPrint,
                    refundLocationFor = viewModel::getRefundLocation,
                    processorFor = viewModel::getPaymentProcessor,
                    onPaymentClick = { payment ->
                        if (isPrintMode) {
                            viewModel.togglePaymentSelection(payment)
                        } else {
                            // Show payment detail bottom sheet
                            viewModel.showPaymentDetail(payment)
                        }
                    },
                    onLoadMore = {},
                    onRefresh = { viewModel.refresh() }
                )
            }

            is PaymentsState.Error -> {
                ErrorContent(
                    modifier = Modifier.padding(paddingValues),
                    message = currentState.message,
                    onRetry = { viewModel.loadPayments() }
                )
            }
        }

        // Filter Dialog
        if (showFilterDialog) {
            FilterDialog(
                currentDateRange = filterDateRange,
                onDateRangeSelected = { filter ->
                    viewModel.setDateRangeFilter(filter)
                    showFilterDialog = false
                },
                onDismiss = { showFilterDialog = false }
            )
        }

        // Print Dialog
        if (showPrintDialog) {
            PaymentPrintDialog(
                selectedCount = selectedPaymentsForPrint.size,
                imprimiendo = imprimiendo,
                deteniendo = deteniendo,
                aviso = avisoDeImpresion,
                onConfirm = { printMode ->
                    viewModel.printSelectedPayments(printMode)
                },
                onDismiss = { viewModel.dismissPrintDialog() }
            )
        }

        // Payment Detail Bottom Sheet (for refund initiation)
        if (showPaymentDetailSheet && selectedPaymentForDetail != null) {
            val refundAvailability = viewModel.getRefundAvailability(selectedPaymentForDetail!!, devolucionesPorConfirmar)
            val refundLocation = viewModel.getRefundLocation(selectedPaymentForDetail!!)
            val processor = viewModel.getPaymentProcessor(selectedPaymentForDetail!!)
            PaymentDetailBottomSheet(
                payment = selectedPaymentForDetail!!,
                venueZoneId = viewModel.venueZoneId,
                canProcessRefund = canProcessRefund,
                canRefundOnCurrentDevice = refundAvailability.canRefund,
                nonRefundableReasonOverride = refundAvailability.reason,
                refundLocation = refundLocation,
                processor = processor,
                onDismiss = { viewModel.dismissPaymentDetail() },
                onRefundClick = { payment ->
                    viewModel.initiateRefund(payment)
                }
            )
        }
    }
}

/**
 * Payments Content
 *
 * Displays list of payments with pagination.
 */
@Composable
private fun PaymentsContent(
    modifier: Modifier = Modifier,
    payments: List<Payment>,
    venueZoneId: ZoneId,
    hasMore: Boolean,
    currentPage: Int,
    totalPages: Int,
    totalCount: Int,
    dateRangeLabel: String,
    isLoadingMore: Boolean = false,
    isRefreshing: Boolean = false,
    isPrintMode: Boolean = false,
    selectedPaymentIds: Set<String> = emptySet(),
    refundLocationFor: (Payment) -> RefundLocation = { RefundLocation.NotApplicable },
    processorFor: (Payment) -> ProcessorType? = { null },
    onPaymentClick: (Payment) -> Unit = {},
    onLoadMore: () -> Unit,
    onRefresh: () -> Unit
) {
    // FIX: Use payments.size as fallback when totalCount is 0 but payments exist
    val displayCount = if (totalCount > 0) totalCount else payments.size

    Column(
        modifier = modifier.fillMaxSize()
    ) {
        // Summary Header - Full width banner (no margins, before ResponsiveScaffold)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left side: Title and count in one line
                Row(
                    // Cede el espacio a la etiqueta de selección: si no cabe todo, se recorta la fecha, no «1 seleccionado».
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = dateRangeLabel,
                        modifier = Modifier.weight(1f, fill = false),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "$displayCount pagos",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Show selection count when in print mode
                if (isPrintMode && selectedPaymentIds.isNotEmpty()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "${selectedPaymentIds.size} seleccionado${if (selectedPaymentIds.size == 1) "" else "s"}",
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Print mode hint
        if (isPrintMode) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
            ) {
                Text(
                    text = "Toca los pagos para seleccionarlos (máx. 20)",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        // Content with ResponsiveScaffold (for LocalResponsiveSizes)
        ResponsiveScaffold(
            modifier = Modifier.weight(1f),
            scrollable = false
        ) {
            val sizes = LocalResponsiveSizes.current

            // Payment List with Pull-to-Refresh
            AvoqadoPullToRefresh(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize()
            ) {
                if (payments.isEmpty() && !hasMore) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(sizes.paddingScreen),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No hay pagos en este período",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(
                            items = payments,
                            key = { payment -> payment.id }
                        ) { payment ->
                            // Cache per-payment lookups so the row doesn't
                            // recompute on every recomposition (both reads
                            // hit SecureStorage internally).
                            val refundLocation = remember(payment.id) {
                                refundLocationFor(payment)
                            }
                            val processor = remember(payment.id) {
                                processorFor(payment)
                            }
                            PaymentCard(
                                payment = payment,
                                venueZoneId = venueZoneId,
                                isPrintMode = isPrintMode,
                                isSelected = payment.id in selectedPaymentIds,
                                refundLocation = refundLocation,
                                processor = processor,
                                onClick = { onPaymentClick(payment) }
                            )
                        }

                        // Load More Button
                        if (hasMore) {
                            item {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isLoadingMore) {
                                        CircularProgressIndicator()
                                    } else {
                                        Button(
                                            onClick = onLoadMore,
                                            modifier = Modifier.padding(vertical = sizes.spacingMedium)
                                        ) {
                                            Text("Cargar más ($currentPage/$totalPages)")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Payment Card
 *
 * Displays individual payment information.
 * Supports print mode with checkbox selection.
 */
@Composable
private fun PaymentCard(
    payment: Payment,
    venueZoneId: ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO,
    modifier: Modifier = Modifier,
    isPrintMode: Boolean = false,
    isSelected: Boolean = false,
    refundLocation: RefundLocation = RefundLocation.NotApplicable,
    processor: ProcessorType? = null,
    onClick: () -> Unit = {}
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (isPrintMode) {
                    Modifier.toggleable(
                        value = isSelected,
                        onValueChange = { onClick() }
                    )
                } else {
                    Modifier.clickable { onClick() }
                }
            ),
        shape = MaterialTheme.shapes.medium,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Checkbox (only in print mode)
            if (isPrintMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onClick() },
                    modifier = Modifier.padding(end = 12.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f)
            ) {
                // Header Row (Amount + Method/Refund Badge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = payment.formatTotalAmount(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        // Red for refunds, standard text for normal payments
                        color = if (payment.isRefund)
                            MaterialTheme.colorScheme.error
                        else
                            MaterialTheme.colorScheme.onSurface
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val isRefunded = (payment.refundedAmount ?: BigDecimal.ZERO) > BigDecimal.ZERO
                        // Processor origin badge (always visible when known)
                        ProcessorBadge(processor = processor)
                        // Refund badge (if refund)
                        if (payment.isRefund) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.errorContainer
                            ) {
                                Text(
                                    text = "Reembolso",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        } else if (isRefunded) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.errorContainer
                            ) {
                                Text(
                                    text = if (payment.isFullyRefunded) "Reembolsado" else "Reembolso parcial",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }

                        // Payment method / card brand badge
                        if (payment.cardBrand != null) {
                            CardBrandIcon(cardBrand = payment.cardBrand)
                        } else {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = when (payment.method) {
                                    PaymentMethod.CASH -> MaterialTheme.colorScheme.secondaryContainer
                                    PaymentMethod.CARD -> MaterialTheme.colorScheme.primaryContainer
                                    PaymentMethod.VOUCHER -> MaterialTheme.colorScheme.tertiaryContainer
                                    PaymentMethod.OTHER -> MaterialTheme.colorScheme.surfaceVariant
                                }
                            ) {
                                Text(
                                    text = payment.method.label,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when (payment.method) {
                                        PaymentMethod.CASH -> MaterialTheme.colorScheme.onSecondaryContainer
                                        PaymentMethod.CARD -> MaterialTheme.colorScheme.onPrimaryContainer
                                        PaymentMethod.VOUCHER -> MaterialTheme.colorScheme.onTertiaryContainer
                                        PaymentMethod.OTHER -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }

                // ─── Refund-location warning (only when not refundable here) ──
                // Sits between the amount/badges header row and the source
                // row so the operator notices it before tapping the card.
                // Silent for: Here (happy path), NotApplicable (cash, refund
                // rows, already refunded, failed/pending — other badges
                // already convey that state).
                RefundLocationBadge(refundLocation)

                Spacer(modifier = Modifier.height(4.dp))

                // Source (Table or Fast Payment)
                if (payment.orderNumber != null || payment.tableName != null) {
                    Row {
                        Text(
                            text = "Folio: ",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val displayOrderNumber = OrderNumberFormatter.display(payment.orderNumber)
                        Text(
                            text = displayOrderNumber ?: payment.orderNumber ?: "N/A",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        if (payment.tableName != null) {
                            Text(
                                text = " • ${payment.getSourceLabel()}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    payment.getSourceLabel()?.let { origen ->
                        Text(
                            text = origen,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Staff Member
                if (payment.processedBy != null) {
                    Text(
                        text = "Procesado por: ${payment.processedBy.getFullName()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Timestamp
                Text(
                    text = payment.formatTimestamp(venueZoneId),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Tip (if present)
                if (payment.tipAmount > BigDecimal.ZERO) {
                    Spacer(modifier = Modifier.height(4.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Propina",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = payment.formatTipAmount(),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

/**
 * Processor origin badge.
 *
 * Always visible (when [processor] is non-null) to make it clear at a
 * glance which terminal type processed each payment. Pairs with
 * [RefundLocationBadge] which adds an additional warning only when the
 * refund must happen on a different terminal.
 *
 * Renders nothing for null processor (cash, voucher, refund rows, etc.)
 * — the existing Method/CardBrand badge already conveys that.
 */
@Composable
internal fun ProcessorBadge(
    processor: ProcessorType?,
    modifier: Modifier = Modifier,
) {
    if (processor == null) return

    val label = when (processor) {
        ProcessorType.BLUMON -> "PAX·Blumon"
        ProcessorType.ANGELPAY -> "Nexgo·AngelPay"
    }
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Refund-location warning badge.
 *
 * Renders an inline amber "Reembolsa en X" hint when [location] indicates
 * the refund must happen elsewhere (different processor or different
 * physical device). Silent for [RefundLocation.Here] and
 * [RefundLocation.NotApplicable] — no badge, no spacing.
 *
 * Kept as a standalone composable so the same widget can be reused in
 * [PaymentDetailBottomSheet] for consistency.
 */
@Composable
internal fun RefundLocationBadge(
    location: RefundLocation,
    modifier: Modifier = Modifier,
) {
    val label = when (location) {
        is RefundLocation.OtherProcessor -> when (location.processor) {
            ProcessorType.BLUMON -> "Reembolsa en PAX·Blumon"
            ProcessorType.ANGELPAY -> "Reembolsa en Nexgo·AngelPay"
        }
        is RefundLocation.OtherDevice -> "Reembolsa en otro TPV"
        RefundLocation.Here, RefundLocation.NotApplicable -> return
    }

    Spacer(modifier = Modifier.height(6.dp))
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.avoqadoColors.statusWarning.copy(alpha = 0.18f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "↗",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.avoqadoColors.statusWarning,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.avoqadoColors.statusWarning,
            )
        }
    }
}

/**
 * Error Content
 *
 * Displays error message with retry button.
 */
@Composable
private fun ErrorContent(
    modifier: Modifier = Modifier,
    message: String,
    onRetry: () -> Unit
) {
    // 🩹 Center when short, scroll when a long error message pushes the button off-screen.
    BoxWithConstraints(
        modifier = modifier.fillMaxSize()
    ) {
        val minContentHeight = maxHeight
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minContentHeight)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onRetry) {
                Text("Reintentar")
            }
        }
    }
}

/**
 * Filter Dialog
 *
 * Simple date range filter dialog.
 */
@Composable
private fun FilterDialog(
    currentDateRange: DateRangeFilter,
    onDateRangeSelected: (DateRangeFilter) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filtrar por período") },
        text = {
            Column {
                DateRangeFilter.entries.forEach { filter ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = currentDateRange == filter,
                            onClick = { onDateRangeSelected(filter) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(filter.label)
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

/**
 * Payment Print Dialog
 *
 * Dialog for selecting print options.
 * Options: Individual (one receipt per payment) or Summary (all in one receipt)
 */
@Composable
private fun PaymentPrintDialog(
    selectedCount: Int,
    imprimiendo: Boolean,
    deteniendo: Boolean,
    aviso: String?,
    onConfirm: (PaymentPrintMode) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedMode by remember { mutableStateOf(PaymentPrintMode.SUMMARY) }

    AlertDialog(
        onDismissRequest = { if (!imprimiendo) onDismiss() }, // Un toque afuera no detiene la tanda; «Cancelar» sí.
        title = { Text("Imprimir pagos") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // hz:7a1c7b0b:D1: arriba de todo, para que se lea sin bajar.
                if (aviso != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = aviso,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }

                // Selection count
                Text(
                    text = "$selectedCount pago${if (selectedCount != 1) "s" else ""} seleccionado${if (selectedCount != 1) "s" else ""}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                // Print mode options
                Text(
                    text = "Modo de impresión",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                // Individual option
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = selectedMode == PaymentPrintMode.INDIVIDUAL,
                            enabled = !imprimiendo,
                            onValueChange = { selectedMode = PaymentPrintMode.INDIVIDUAL }
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selectedMode == PaymentPrintMode.INDIVIDUAL,
                        enabled = !imprimiendo,
                        onClick = { selectedMode = PaymentPrintMode.INDIVIDUAL }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Individual",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "Un ticket por pago",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Summary option
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = selectedMode == PaymentPrintMode.SUMMARY,
                            enabled = !imprimiendo,
                            onValueChange = { selectedMode = PaymentPrintMode.SUMMARY }
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selectedMode == PaymentPrintMode.SUMMARY,
                        enabled = !imprimiendo,
                        onClick = { selectedMode = PaymentPrintMode.SUMMARY }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Resumen",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "Todos los pagos en un ticket",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Warning for many individual prints
                if (selectedMode == PaymentPrintMode.INDIVIDUAL && selectedCount > 10) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = "Se imprimirán $selectedCount tickets. Considera usar modo Resumen.",
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedMode) },
                enabled = !imprimiendo && selectedCount > 0
            ) {
                Text(if (imprimiendo) "Imprimiendo…" else "Imprimir")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !deteniendo) {
                Text(if (deteniendo) "Deteniendo…" else "Cancelar")
            }
        }
    )
}

// Previews

@Preview(showBackground = true)
@Composable
private fun PaymentCardPreview() {
    AvoqadoTheme {
        PaymentCard(
            payment = Payment(
                id = "payment-1",
                orderId = "order-1",
                orderNumber = "ORD-001",
                venueId = "venue-1",
                amount = BigDecimal("125.50"),
                tipAmount = BigDecimal("24.50"),
                totalAmount = BigDecimal("150.00"),
                method = PaymentMethod.CARD,
                processedBy = StaffSummary("staff-1", "Juan", "Pérez"),
                createdAt = Instant.now(),
                status = PaymentStatus.COMPLETED,
                tableName = "5"
            )
        )
    }
}
