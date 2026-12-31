package com.jaac.avoqado_tpv.features.payments.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.TerminalConfig
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.cobropropio.TextosDeLaDevolucion
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.payment.domain.processor.RefundLocation
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundRecorder
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import com.jaac.avoqado_tpv.features.payments.domain.models.ResultadoLigaRecibo
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.refund.presentation.ImportePedido
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/**
 * Payments ViewModel
 *
 * Manages payment history screen state and business logic.
 * Fetches paginated payment list with filtering options.
 *
 * **Features:**
 * - Paginated payment list (20 items per page)
 * - Date range filter (last 7 days, 30 days, custom)
 * - Payment method filter (CASH, CARD, all)
 * - Pull-to-refresh support
 * - Load more pagination
 *
 * **Pattern**: Toast POS + Square Terminal
 * - Simple list with "Load More" button
 * - Date range filter for reconciliation
 * - Method filter for commission tracking
 *
 * **Usage:**
 * ```kotlin
 * @Composable
 * fun PaymentsScreen(viewModel: PaymentsViewModel = hiltViewModel()) {
 *     val state by viewModel.state.collectAsStateWithLifecycle()
 *
 *     when (val currentState = state) {
 *         is PaymentsState.Loading -> AvoqadoLoadingOverlay()
 *         is PaymentsState.Success -> PaymentsContent(currentState.payments)
 *         is PaymentsState.Error -> ErrorMessage(currentState.message)
 *     }
 * }
 * ```
 */
@HiltViewModel
class PaymentsViewModel @Inject constructor(
    private val paymentRepository: PaymentRepository,
    private val secureStorage: SecureStorage,
    private val permissionsRepository: PermissionsRepository,
    private val printerManager: PrinterManager,
    /** ⏰ Decide el corte de AngelPay (11 pm del día de la venta); inyectable para las pruebas. */
    private val clock: java.time.Clock = java.time.Clock.systemUTC(),
    /** 📒 Dice si un pago tiene una devolución de AngelPay por confirmar o registrar. `null` en pruebas que no lo usan. */
    private val recordAngelPayRefundUseCase: com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordAngelPayRefundUseCase? = null,
    /** Dice si aquí cobra el motor propio, que sólo devuelve ventas completas. `null` en pruebas que no lo usan. */
    private val initializationManager: InitializationManager? = null,
) : ViewModel() {

    // 📒 Pagos con una devolución que ya salió hacia AngelPay y no se ha confirmado (o que se aprobó y falta registrarla).
    // Pasado el corte ÉSTOS sí se dejan abrir: no se le vuelve a pedir nada a AngelPay, sólo se confirma con su historial y
    // se registra (auditoría del 29-sep, P1: sin esto quedaban sin salida y la venta seguía contando como ingreso).
    private val _devolucionesPorConfirmar = MutableStateFlow<Set<String>>(emptySet())
    val devolucionesPorConfirmar: StateFlow<Set<String>> = _devolucionesPorConfirmar.asStateFlow()

    // ══════════════════════════════════════════════════════════════════════
    // STATE
    // ══════════════════════════════════════════════════════════════════════

    private val _state = MutableStateFlow<PaymentsState>(PaymentsState.Loading)
    val state: StateFlow<PaymentsState> = _state.asStateFlow()

    val venueZoneId: java.time.ZoneId
        get() = com.jaac.avoqado_tpv.core.util.VenueTimeZone.get(secureStorage)

    private val _filterDateRange = MutableStateFlow(DateRangeFilter.LAST_7_DAYS)
    val filterDateRange: StateFlow<DateRangeFilter> = _filterDateRange.asStateFlow()

    private val _filterPaymentMethod = MutableStateFlow<PaymentMethod?>(null)
    val filterPaymentMethod: StateFlow<PaymentMethod?> = _filterPaymentMethod.asStateFlow()

    // Pull-to-refresh state
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // ══════════════════════════════════════════════════════════════════════
    // PRINT MODE STATE
    // ══════════════════════════════════════════════════════════════════════

    private val _isPrintMode = MutableStateFlow(false)
    val isPrintMode: StateFlow<Boolean> = _isPrintMode.asStateFlow()

    private val _selectedPaymentsForPrint = MutableStateFlow<Set<String>>(emptySet())
    val selectedPaymentsForPrint: StateFlow<Set<String>> = _selectedPaymentsForPrint.asStateFlow()

    private val _showPrintDialog = MutableStateFlow(false)
    val showPrintDialog: StateFlow<Boolean> = _showPrintDialog.asStateFlow()

    /** hz:7a1c7b0b:D1: hay una impresión en curso; otro toque no manda otra. */
    private val _imprimiendo = MutableStateFlow(false)
    val imprimiendo: StateFlow<Boolean> = _imprimiendo.asStateFlow()

    /** «Cancelar» a media tanda: se acaba el ticket en curso y ya no se manda el siguiente. */
    private val _deteniendo = MutableStateFlow(false)
    val deteniendo: StateFlow<Boolean> = _deteniendo.asStateFlow()

    /** hz:7a1c7b0b:D1: por qué no salió el ticket, con las palabras que lee la CAJERA; null = nada que avisar. */
    private val _avisoDeImpresion = MutableStateFlow<String?>(null)
    val avisoDeImpresion: StateFlow<String?> = _avisoDeImpresion.asStateFlow()

    // ══════════════════════════════════════════════════════════════════════
    // PAYMENT DETAIL STATE (for bottom sheet)
    // ══════════════════════════════════════════════════════════════════════

    private val _selectedPaymentForDetail = MutableStateFlow<Payment?>(null)
    val selectedPaymentForDetail: StateFlow<Payment?> = _selectedPaymentForDetail.asStateFlow()

    private val _showPaymentDetailSheet = MutableStateFlow(false)
    val showPaymentDetailSheet: StateFlow<Boolean> = _showPaymentDetailSheet.asStateFlow()

    /**
     * Whether current user can process refunds.
     *
     * Uses backend permissions (payments:refund) to match server authorization.
     * Defaults to false until permissions are loaded.
     */
    private val _canProcessRefund = MutableStateFlow(false)
    val canProcessRefund: StateFlow<Boolean> = _canProcessRefund.asStateFlow()

    /** Sube con cada pago que alguien abre aquí: lo que busca la caja sólo se enseña si nadie abrió otro mientras tanto (hz:15ec4b14:D7). */
    private var aperturas = 0

    /** El pago que SÍ se abrió aquí, como estaba entonces, y lo que pidió la caja de él. */
    private var abiertoPorLaCaja: Pair<Payment, ImportePedido>? = null

    // Payment selected for refund (to be passed to navigation)
    private val _paymentForRefund = MutableStateFlow<Payment?>(null)
    val paymentForRefund: StateFlow<Payment?> = _paymentForRefund.asStateFlow()

    // Pagination state
    private var currentPage = 1
    private var totalPages = 1
    private var queryGeneration = 0
    private var rawPayments = emptyList<Payment>()
    private var pendingRefundOrders = emptySet<String>()

    // ══════════════════════════════════════════════════════════════════════
    // INITIALIZATION
    // ══════════════════════════════════════════════════════════════════════

    init {
        // Antes de la primera consulta, para no perder un reembolso que se registre mientras contesta. Eligiendo tickets se espera a
        // que termine: recargar deja sólo los primeros 20 y le quitaría lo elegido más abajo.
        viewModelScope.launch {
            RefundRecorder.registrados.drop(1).collect {
                _isPrintMode.first { eligiendo -> !eligiendo }
                refresh()
            }
        }
        loadPayments()
        refreshRefundPermission()
    }

    // ══════════════════════════════════════════════════════════════════════
    // PUBLIC METHODS
    // ══════════════════════════════════════════════════════════════════════

    /**
     * Load payments for current filters
     *
     * Resets pagination and fetches first page.
     * Called when user changes filters or pulls to refresh.
     */
    fun loadPayments() {
        val generation = ++queryGeneration
        _isRefreshing.value = false
        refreshRefundPermission()
        viewModelScope.launch {
            try {
                if (generation != queryGeneration) return@launch
                Timber.d("💳 [PaymentsViewModel] Loading payments (page 1)")

                _state.value = PaymentsState.Loading

                // Reset pagination
                currentPage = 1

                // Get venue ID
                val venueId = secureStorage.getVenueId()
                if (venueId.isNullOrEmpty()) {
                    Timber.e("❌ [PaymentsViewModel] No venueId found")
                    _state.value = PaymentsState.Error("No se encontró el ID de la sucursal")
                    return@launch
                }

                // Calculate date range
                val (fromDate, toDate) = getDateRange()

                Timber.d("📅 [PaymentsViewModel] Date range: $fromDate to $toDate")

                // Fetch payments
                val result = paymentRepository.getPaymentHistory(
                    venueId = venueId,
                    pageNumber = 1,
                    pageSize = 20,
                    fromDate = fromDate,
                    toDate = toDate,
                    staffId = null  // TODO: Add staff filter in future
                )

                if (generation != queryGeneration) return@launch
                when (result) {
                    is Result.Success -> {
                        val data = result.data

                        // Calculate total pages
                        totalPages = (data.total + 19) / 20  // Round up

                        Timber.i("✅ [PaymentsViewModel] Loaded ${data.payments.size} payments (page $currentPage/$totalPages)")
                        currentPage = 1
                        rawPayments = data.payments.associateBy { it.id }.values.toList()
                        val displayPayments = mergeRefundsForDisplay(rawPayments)

                        _state.value = PaymentsState.Success(
                            payments = displayPayments,
                            hasMore = data.hasMore,
                            currentPage = currentPage,
                            totalPages = totalPages,
                            totalCount = data.total
                        )
                    }

                    is Result.Error -> {
                        val errorMessage = when (result.exception) {
                            is com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError -> {
                                "No se pudo conectar al servidor.\nVerifica tu conexión a internet."
                            }
                            is com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError -> {
                                val httpError = result.exception as com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError
                                when (httpError.code) {
                                    401 -> "Sesión expirada. Por favor inicia sesión nuevamente."
                                    403 -> "No tiene permisos para ver los pagos."
                                    404 -> "No se encontraron pagos."
                                    else -> "Error del servidor (${httpError.code}).\nIntenta nuevamente."
                                }
                            }
                            else -> {
                                "Error cargando pagos.\nIntenta nuevamente."
                            }
                        }

                        Timber.e("❌ [PaymentsViewModel] Error: $errorMessage")
                        _state.value = PaymentsState.Error(errorMessage)
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [PaymentsViewModel] Unexpected error")
                if (generation == queryGeneration) _state.value = PaymentsState.Error("Error inesperado.\nIntenta nuevamente.")
            }
        }
    }

    /**
     * Refresh payments (Pull-to-refresh)
     *
     * Reloads payments without showing full-screen loading.
     * Shows only the pull-to-refresh indicator.
     */
    fun refresh() {
        // Aún no hay lista que conservar: si esta consulta falla se tiene que decir, y no quedarse en «Cargando pagos...».
        if (_state.value is PaymentsState.Loading) return loadPayments()
        val generation = ++queryGeneration
        val previous = _state.value
        if (previous is PaymentsState.LoadingMore) {
            _state.value = PaymentsState.Success(previous.payments, true, previous.currentPage, previous.totalPages, previous.totalCount)
        }
        _isRefreshing.value = true
        viewModelScope.launch {
            if (generation != queryGeneration) return@launch
            try {
                Timber.d("🔄 [PaymentsViewModel] Pull-to-refresh")

                // Reset pagination
                currentPage = 1

                // Get venue ID
                val venueId = secureStorage.getVenueId()
                if (venueId.isNullOrEmpty()) {
                    Timber.e("❌ [PaymentsViewModel] No venueId found")
                    return@launch
                }

                // Calculate date range
                val (fromDate, toDate) = getDateRange()

                // Fetch payments
                val result = paymentRepository.getPaymentHistory(
                    venueId = venueId,
                    pageNumber = 1,
                    pageSize = 20,
                    fromDate = fromDate,
                    toDate = toDate,
                    staffId = null
                )

                if (generation != queryGeneration) return@launch
                when (result) {
                    is Result.Success -> {
                        val data = result.data
                        totalPages = (data.total + 19) / 20

                        Timber.i("✅ [PaymentsViewModel] Refreshed ${data.payments.size} payments")
                        currentPage = 1
                        rawPayments = data.payments.associateBy { it.id }.values.toList()
                        val displayPayments = mergeRefundsForDisplay(rawPayments)

                        _state.value = PaymentsState.Success(
                            payments = displayPayments,
                            hasMore = data.hasMore,
                            currentPage = currentPage,
                            totalPages = totalPages,
                            totalCount = data.total
                        )
                        // La hoja abierta trae una copia: que no siga ofreciendo «Reembolsar» un pago que la lista ya da por devuelto.
                        _selectedPaymentForDetail.update { abierto -> displayPayments.firstOrNull { it.id == abierto?.id } ?: abierto }
                    }

                    is Result.Error -> {
                        Timber.e("❌ [PaymentsViewModel] Refresh error: ${result.exception}")
                        // Keep existing data on refresh error, just log it
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [PaymentsViewModel] Refresh failed")
            } finally {
                if (generation == queryGeneration) _isRefreshing.value = false
            }
        }
    }

    /**
     * Load next page of payments
     *
     * Appends new payments to existing list.
     * Called when user scrolls to bottom or taps "Load More".
     */
    fun loadMore() {
        val generation = queryGeneration
        viewModelScope.launch {
            if (generation != queryGeneration || _isRefreshing.value) return@launch
            try {
                val currentState = _state.value
                if (currentState !is PaymentsState.Success || !currentState.hasMore) {
                    Timber.d("⚠️ [PaymentsViewModel] No more payments to load")
                    return@launch
                }

                Timber.d("💳 [PaymentsViewModel] Loading more payments (page ${currentPage + 1})")

                _state.value = PaymentsState.LoadingMore(
                    payments = currentState.payments,
                    currentPage = currentState.currentPage,
                    totalPages = currentState.totalPages,
                    totalCount = currentState.totalCount
                )

                val nextPage = currentState.currentPage + 1

                // Get venue ID
                val venueId = secureStorage.getVenueId()
                if (venueId.isNullOrEmpty()) {
                    Timber.e("❌ [PaymentsViewModel] No venueId found")
                    _state.value = currentState  // Revert to previous state
                    return@launch
                }

                // Calculate date range
                val (fromDate, toDate) = getDateRange()

                // Fetch next page
                val result = paymentRepository.getPaymentHistory(
                    venueId = venueId,
                    pageNumber = nextPage,
                    pageSize = 20,
                    fromDate = fromDate,
                    toDate = toDate,
                    staffId = null
                )

                if (generation != queryGeneration) return@launch
                when (result) {
                    is Result.Success -> {
                        val data = result.data
                        currentPage = nextPage
                        totalPages = (data.total + 19) / 20

                        // Append new payments to existing list
                        rawPayments = (rawPayments + data.payments).associateBy { it.id }.values.toList()
                        val allPayments = mergeRefundsForDisplay(rawPayments)

                        Timber.i("✅ [PaymentsViewModel] Loaded ${data.payments.size} more payments (total: ${allPayments.size})")

                        _state.value = PaymentsState.Success(
                            payments = allPayments,
                            hasMore = data.hasMore,
                            currentPage = currentPage,
                            totalPages = totalPages,
                            totalCount = data.total
                        )
                    }

                    is Result.Error -> {
                        Timber.e("❌ [PaymentsViewModel] Error loading more: ${result.exception}")
                        _state.value = currentState  // Revert to previous state
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [PaymentsViewModel] Unexpected error loading more")
            }
        }
    }

    /**
     * Change date range filter
     *
     * Reloads payments with new date range.
     */
    fun setDateRangeFilter(filter: DateRangeFilter) {
        if (_filterDateRange.value != filter) {
            Timber.d("📅 [PaymentsViewModel] Changing date range filter to: $filter")
            _filterDateRange.value = filter
            loadPayments()
        }
    }

    /**
     * Change payment method filter
     *
     * Reloads payments with new method filter.
     * Note: Backend filter not implemented yet, so we filter client-side.
     */
    fun setPaymentMethodFilter(method: PaymentMethod?) {
        if (_filterPaymentMethod.value != method) {
            Timber.d("💳 [PaymentsViewModel] Changing payment method filter to: $method")
            _filterPaymentMethod.value = method
            loadPayments()
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // PRINT MODE METHODS
    // ══════════════════════════════════════════════════════════════════════

    /**
     * Toggle print mode on/off
     *
     * When enabled, payments can be selected for printing.
     * When disabled, clears selection and hides dialog.
     */
    fun togglePrintMode(enabled: Boolean) {
        if (_imprimiendo.value) return // A media impresión no se pierde la selección ni el aviso.
        Timber.d("🖨️ [PaymentsViewModel] Print mode: $enabled")
        cambiarModoDeImprimir(enabled)
    }

    private fun cambiarModoDeImprimir(enabled: Boolean) {
        _isPrintMode.value = enabled

        // Clear selection when disabling print mode
        if (!enabled) {
            _selectedPaymentsForPrint.value = emptySet()
            _showPrintDialog.value = false
            _avisoDeImpresion.value = null
        }
    }

    /**
     * Toggle payment selection for printing
     *
     * Max 20 payments can be selected (memory safety for 1GB RAM).
     */
    fun togglePaymentSelection(payment: Payment) {
        val paymentId = payment.id
        val currentSelection = _selectedPaymentsForPrint.value.toMutableSet()

        if (paymentId in currentSelection) {
            currentSelection.remove(paymentId)
            Timber.d("🖨️ [PaymentsViewModel] Deselected payment: $paymentId")
        } else {
            // Max 20 payments check
            if (currentSelection.size >= 20) {
                Timber.w("⚠️ [PaymentsViewModel] Max 20 payments can be printed at once")
                return
            }
            currentSelection.add(paymentId)
            Timber.d("🖨️ [PaymentsViewModel] Selected payment: $paymentId (total: ${currentSelection.size})")
        }

        _selectedPaymentsForPrint.value = currentSelection
    }

    /**
     * Show print dialog
     *
     * Only shows if at least one payment is selected.
     */
    fun showPrintDialog() {
        if (_selectedPaymentsForPrint.value.isEmpty()) {
            Timber.w("⚠️ [PaymentsViewModel] No payments selected for printing")
            return
        }
        Timber.d("🖨️ [PaymentsViewModel] Showing print dialog (${_selectedPaymentsForPrint.value.size} payments)")
        _showPrintDialog.value = true
    }

    /**
     * Dismiss print dialog. A media impresión detiene la tanda; la ventana se cierra al terminar el ticket en curso.
     */
    fun dismissPrintDialog() {
        if (_imprimiendo.value) {
            _deteniendo.value = true
            return
        }
        _showPrintDialog.value = false
        _avisoDeImpresion.value = null
    }

    /**
     * Print selected payments
     *
     * hz:7a1c7b0b:D1: al primer ticket que no sale se detiene y lo dice; lo que falta sigue seleccionado para reintentar.
     *
     * @param printMode INDIVIDUAL (one receipt per payment) or SUMMARY (all in one)
     */
    fun printSelectedPayments(printMode: PaymentPrintMode) {
        if (_imprimiendo.value) return
        _imprimiendo.value = true
        _deteniendo.value = false
        _avisoDeImpresion.value = null
        viewModelScope.launch {
            var salieron = 0
            var porImprimir = 0
            fun avisar(causa: String?) {
                val parcial = if (salieron > 0) " Van $salieron de $porImprimir tickets; lo que falta sigue seleccionado." else ""
                _avisoDeImpresion.value = (causa ?: "No se pudo imprimir. Intenta de nuevo.") + parcial
            }
            try {
                val currentState = _state.value
                if (currentState !is PaymentsState.Success && currentState !is PaymentsState.LoadingMore) {
                    Timber.w("⚠️ [PaymentsViewModel] Cannot print - payments not loaded")
                    avisar(null)
                    return@launch
                }

                // Get payments list from current state
                val payments = when (currentState) {
                    is PaymentsState.Success -> currentState.payments
                    is PaymentsState.LoadingMore -> currentState.payments
                    else -> emptyList()
                }

                // Get selected payments
                val selectedIds = _selectedPaymentsForPrint.value
                val selectedPayments = payments.filter { it.id in selectedIds }

                // La lista cambió con pagos ya elegidos (se actualizó, o un reembolso se juntó con su pago): se dice antes de imprimir.
                if (selectedPayments.size < selectedIds.size || selectedPayments.isEmpty()) {
                    Timber.w("⚠️ [PaymentsViewModel] ${selectedIds.size - selectedPayments.size} selected payments are no longer listed")
                    _selectedPaymentsForPrint.value = selectedPayments.map { it.id }.toSet()
                    avisar(
                        if (selectedPayments.isEmpty()) "Los pagos que elegiste ya no están en la lista. Elígelos otra vez."
                        else "La lista cambió y algunos pagos que elegiste ya no están. Toca «Imprimir» para sacar los que quedan, o «Cancelar» para elegir otra vez."
                    )
                    return@launch
                }

                Timber.i("🖨️ [PaymentsViewModel] Printing ${selectedPayments.size} payments (mode: $printMode)")

                val venueName = secureStorage.getVenueName()
                porImprimir = selectedPayments.size

                when (printMode) {
                    PaymentPrintMode.INDIVIDUAL -> {
                        val venueId = secureStorage.getVenueId()

                        // Print each payment individually
                        selectedPayments.forEach { payment ->
                            // 🔴 La liga del recibo NO viaja en el historial: se pide por cobro para
                            // poder dibujar el QR de facturación. Nunca bloquea la impresión — sin
                            // liga el ticket sale igual, sólo que sin QR (y sin la leyenda).
                            // Ya cancelada, la siguiente liga (hasta 5 s) no se pide.
                            val liga = venueId?.takeUnless { _deteniendo.value }?.let { paymentRepository.getReceiptLink(it, payment.id) }
                            val obtenida = liga as? ResultadoLigaRecibo.Obtenida
                            if (obtenida == null) {
                                Timber.w("🧾 [PaymentsViewModel] Sin liga de recibo para ${payment.id} — ticket sin QR")
                            }

                            if (_deteniendo.value) {
                                _showPrintDialog.value = false
                                return@launch
                            }

                            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { printerManager.printPaymentHistoryReceipt(
                                payment = payment,
                                venueName = venueName,
                                receiptUrl = obtenida?.receiptUrl,
                                autofacturaAvailable = obtenida?.autofacturaAvailable ?: false,
                            ) }
                            if (result.isFailure) {
                                Timber.e("❌ [PaymentsViewModel] Failed to print payment: ${payment.id}")
                                avisar(result.exceptionOrNull()?.message)
                                return@launch
                            }
                            salieron++
                            _selectedPaymentsForPrint.value -= payment.id
                        }
                    }

                    PaymentPrintMode.SUMMARY -> {
                        // Print all payments in one receipt
                        val dateRange = _filterDateRange.value.label
                        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { printerManager.printPaymentsSummary(
                            payments = selectedPayments,
                            dateRangeLabel = dateRange,
                            venueName = venueName
                        ) }
                        if (result.isFailure) {
                            Timber.e("❌ [PaymentsViewModel] Failed to print payments summary")
                            avisar(result.exceptionOrNull()?.message)
                            return@launch
                        }
                    }
                }

                // Close dialog and exit print mode
                cambiarModoDeImprimir(false)

                Timber.i("✅ [PaymentsViewModel] Print completed")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "❌ [PaymentsViewModel] Unexpected error during printing")
                avisar(null)
            } finally {
                _deteniendo.value = false
                _imprimiendo.value = false
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // PAYMENT DETAIL METHODS (for bottom sheet + refund)
    // ══════════════════════════════════════════════════════════════════════

    /**
     * Show payment detail bottom sheet
     *
     * Called when user taps a payment card (not in print mode).
     * Opens bottom sheet with full payment details and refund option.
     */
    fun showPaymentDetail(payment: Payment) {
        aperturas++
        mostrarDetalle(payment)
        viewModelScope.launch { revisarDevolucionPorConfirmar(payment.id) }
    }

    private fun mostrarDetalle(payment: Payment) {
        Timber.d("📋 [PaymentsViewModel] Showing payment detail: ${payment.id}")
        if (yaNoVale(payment)) abiertoPorLaCaja = null
        _selectedPaymentForDetail.value = payment
        _showPaymentDetailSheet.value = true
    }

    /**
     * Abre el detalle de UN pago por su id, aunque no esté entre los últimos que ya bajaron (uno de ayer en un negocio con mucha venta). Contesta
     * null si quedó enfrente y se puede reembolsar aquí; si no, por qué. Es lo que lee la caja que lo pidió (hz:15ec4b14:D7).
     *
     * [deLaCaja]: siempre se le pregunta al SERVIDOR. Con «Pagos» abierto de antes, la lista trae el cobro de hace rato: sin lo que la caja ya
     * devolvió, o sin el número de Blumon que llegó después (visto en la PAX, 30-dic). La lista sólo vale con un SERVIDOR anterior, que ignora
     * el filtro y contesta otro pago; si contesta que no hay ninguno, aquí ya no se puede ver.
     *
     * Mientras se busca, quien usa la terminal pudo abrir otro pago o salir de «Pagos» ([sigueAlFrente]): entonces no se le quita lo que tiene
     * enfrente ni se dice que se abrió. [pedido] sólo queda ligado al pago si se abrió.
     */
    fun abrirPorId(
        paymentId: String,
        deLaCaja: Boolean = false,
        pedido: ImportePedido? = null,
        sigueAlFrente: () -> Boolean = { true },
        contestar: (motivo: String?) -> Unit = {},
    ) {
        val turno = ++aperturas
        fun enLaLista() = when (val actual = _state.value) {
            is PaymentsState.Success -> actual.payments
            is PaymentsState.LoadingMore -> actual.payments
            else -> emptyList()
        }.firstOrNull { it.id == paymentId }
        viewModelScope.launch {
            val pago = enLaLista()?.takeIf { !deLaCaja } ?: run {
                val resultado = paymentRepository.getPaymentHistory(secureStorage.getVenueId().orEmpty(), 1, 1, paymentId = paymentId)
                val pagos = (resultado as? Result.Success)?.data?.payments
                // La lista se mira otra vez: a «Ver en Pagos» el pago le pudo llegar mientras se buscaba.
                pagos?.firstOrNull { it.id == paymentId } ?: enLaLista()?.takeIf { !deLaCaja || !pagos.isNullOrEmpty() }
                    ?: return@launch contestar(if (pagos == null) NO_SE_PUDO_BUSCAR else NO_ESTA_ESE_PAGO)
            }
            _canProcessRefund.value = permissionsRepository.hasPermission("payments:refund")
            revisarDevolucionPorConfirmar(paymentId)
            if (turno != aperturas || !sigueAlFrente()) return@launch contestar(ABRIERON_OTRA_COSA)
            mostrarDetalle(pago)
            val puede = getRefundAvailability(pago)
            val motivo = if (puede.canRefund) null else puede.reason ?: "Este pago no se puede reembolsar en esta terminal."
            // El importe cambia junto con el detalle. Antes se borraba al empezar a buscar, y el detalle que seguía a la vista abría con el total.
            if (deLaCaja) abiertoPorLaCaja = pedido?.takeIf { motivo == null }?.let { pago to it }
            contestar(motivo)
        }
    }

    /**
     * Lo que eligió la caja para [payment], si aquí se abrió para eso y desde entonces no se le reembolsó nada más. Sobrevive a cerrar el detalle o a
     * una tarjeta que no se leyó; se olvida cuando se abre otra solicitud de la caja. Con la lista sin recargar puede seguir saliendo: antes de pedir la
     * tarjeta se le pregunta al SERVIDOR (`otroReembolsoDelCobro`).
     */
    fun importeDeLaCaja(payment: Payment): ImportePedido? = abiertoPorLaCaja?.takeIf { (pago, _) ->
        pago.id == payment.id && (payment.refundedAmount ?: BigDecimal.ZERO) <= (pago.refundedAmount ?: BigDecimal.ZERO)
    }?.second

    /** ¿A [payment] se le registró otro reembolso después de abrirlo la caja? La hoja que ella abrió no puede ofrecer entonces todo lo que queda. */
    private fun yaNoVale(payment: Payment) = abiertoPorLaCaja?.first?.id == payment.id && importeDeLaCaja(payment) == null

    /** ¿Este pago tiene una devolución de AngelPay por confirmar o registrar? Se lee al abrir su detalle (por pago). */
    private suspend fun revisarDevolucionPorConfirmar(paymentId: String) {
        val devoluciones = recordAngelPayRefundUseCase ?: return
        if (currentProcessorType() != ProcessorType.ANGELPAY) return
        val porConfirmar = devoluciones.tieneDevolucionPorResolver(paymentId)
        _devolucionesPorConfirmar.update { if (porConfirmar) it + paymentId else it - paymentId }
    }

    /**
     * Dismiss payment detail bottom sheet
     */
    fun dismissPaymentDetail() {
        Timber.d("📋 [PaymentsViewModel] Dismissing payment detail")
        _showPaymentDetailSheet.value = false
        _selectedPaymentForDetail.value = null
    }

    /**
     * Initiate refund for a payment
     *
     * Called when user taps "Refund" button in payment detail.
     * Sets the payment for refund and triggers navigation.
     *
     * **Pre-conditions checked:**
     * - User has backend permission (payments:refund)
     * - Payment is refundable (not cash, not fully refunded, has merchantAccountId)
     *
     * @param payment Payment to refund
     */
    fun initiateRefund(payment: Payment) {
        val availability = getRefundAvailability(payment)

        // Validate refundability
        if (!availability.canRefund) {
            Timber.w("⚠️ [PaymentsViewModel] Payment not refundable on this device: ${availability.reason}")
            return
        }

        Timber.i("🔄 [PaymentsViewModel] Initiating refund for payment: ${payment.id} | merchant: ${payment.merchantAccountId}")

        // Close detail sheet
        _showPaymentDetailSheet.value = false
        _selectedPaymentForDetail.value = null

        aperturas++
        // Set payment for refund (triggers navigation)
        _paymentForRefund.value = payment
    }

    /**
     * Clear refund navigation state
     *
     * Called after navigation to refund screen is complete.
     */
    fun clearRefundNavigation() {
        _paymentForRefund.value = null
    }

    private fun refreshRefundPermission() {
        viewModelScope.launch {
            val hasPermission = permissionsRepository.hasPermission("payments:refund")
            _canProcessRefund.value = hasPermission
            Timber.d("🔐 Refund permission (payments:refund) = $hasPermission")
        }
    }

    data class RefundAvailability(
        val canRefund: Boolean,
        val reason: String? = null,
    )

    fun getRefundAvailability(
        payment: Payment,
        porConfirmar: Set<String> = _devolucionesPorConfirmar.value,
    ): RefundAvailability {
        if (!_canProcessRefund.value) {
            return RefundAvailability(
                canRefund = false,
                reason = SIN_PERMISO,
            )
        }

        val currentProcessor = currentProcessorType()
        val paymentProcessor = inferPaymentProcessor(payment)

        val orderKey = payment.orderId ?: payment.orderNumber
        if (orderKey in pendingRefundOrders && !(currentProcessor == ProcessorType.ANGELPAY && payment.id in porConfirmar)) {
            return RefundAvailability(false, "Hay un reembolso por confirmar. No vuelvas a reembolsar este pago.")
        }
        if (!payment.isFullyRefunded && yaNoVale(payment)) return RefundAvailability(false, CAMBIO_CON_LA_HOJA_ABIERTA)

        if (paymentProcessor != null && paymentProcessor != currentProcessor) {
            val reason = when (paymentProcessor) {
                ProcessorType.BLUMON ->
                    "Este pago se procesó en PAX/Blumon. Debes hacer el reembolso en ese dispositivo."
                ProcessorType.ANGELPAY ->
                    "Este pago se procesó en Nexgo/AngelPay. Debes hacer el reembolso en ese dispositivo."
            }
            return RefundAvailability(canRefund = false, reason = reason)
        }

        val currentSerial = (secureStorage.getSerialNumber() ?: TerminalConfig.serialNumber).trim()
        val paymentDeviceSerial = payment.deviceSerialNumber?.trim()
        if (paymentDeviceSerial?.isNotBlank() == true &&
            currentSerial.isNotBlank() &&
            !paymentDeviceSerial.equals(currentSerial, ignoreCase = true)
        ) {
            return RefundAvailability(
                canRefund = false,
                reason = "Este pago pertenece a otro dispositivo (${paymentDeviceSerial}). Reembolsa desde ese equipo.",
            )
        }

        // Processor-specific local checks:
        // - BLUMON requires operation number (CancelIcc).
        // - ANGELPAY refund is executed from transactions post-operations, so don't require Blumon fields.
        if (currentProcessor == ProcessorType.ANGELPAY && paymentProcessor == ProcessorType.ANGELPAY) {
            val reason = when {
                payment.status != PaymentStatus.COMPLETED -> "El pago no está completado"
                payment.isFullyRefunded -> "Este pago ya fue reembolsado"
                payment.method == PaymentMethod.CASH -> "Los pagos en efectivo no pueden reembolsarse con tarjeta"
                payment.method != PaymentMethod.CARD -> "Esta forma de pago no admite reembolso"
                payment.merchantAccountId.isNullOrBlank() -> "Información de comercio no disponible"
                // ⏰ Founder y AngelPay, 29-sep: pasado el corte de las 11 pm ya no se puede cancelar desde la terminal, y las
                // devoluciones posteriores están apagadas. Se dice aquí, antes de que el cajero lo intente y falle.
                payment.id !in porConfirmar && !com.jaac.avoqado_tpv.features.payment.domain.processor.AngelPayCorte
                    .sePuedeIntentarDesdeLaTerminal(payment.createdAt, clock.instant()) ->
                    com.jaac.avoqado_tpv.features.payment.domain.processor.AngelPayCorte.MENSAJE_FUERA_DE_CORTE
                else -> null
            }
            return RefundAvailability(
                canRefund = reason == null,
                reason = reason,
            )
        }

        // El motor propio sólo cancela la venta completa: con una parte ya devuelta (aunque fuera como saldo a favor) se niega al confirmar.
        val reason = payment.getNonRefundableReason() ?: TextosDeLaDevolucion.YA_TIENE_UNO.takeIf {
            (payment.refundedAmount ?: BigDecimal.ZERO).signum() > 0 && initializationManager?.lectorDelMotor() == true
        }
        return RefundAvailability(canRefund = reason == null, reason = reason)
    }

    private companion object {
        const val NO_ESTA_ESE_PAGO = "La terminal no encontró ese pago. Puede ser que quien la está usando no pueda ver los cobros de los demás."
        const val ABRIERON_OTRA_COSA = "En la terminal abrieron otra cosa mientras buscaba ese pago. Inténtalo otra vez."
        const val CAMBIO_CON_LA_HOJA_ABIERTA = "A este cobro ya se le hizo otro reembolso. Ciérralo y pídelo otra vez desde la caja."
        const val SIN_PERMISO = "Quien está usando la terminal no tiene permiso para reembolsar. Que entre alguien que sí pueda e inténtalo otra vez."
        const val NO_SE_PUDO_BUSCAR = "La terminal no pudo cargar ese pago. Revisa su conexión e inténtalo otra vez."
    }

    private fun currentProcessorType(): ProcessorType {
        return if (BuildConfig.ENABLE_PAX_SDK) ProcessorType.BLUMON else ProcessorType.ANGELPAY
    }

    /**
     * Public wrapper over [inferPaymentProcessor] for the list/sheet
     * processor badge. Returns null for cash and other cases where the
     * "processor" concept doesn't apply — in those cases no badge is
     * rendered (the existing Method/CardBrand badge already conveys
     * what's needed).
     */
    fun getPaymentProcessor(payment: Payment): ProcessorType? = inferPaymentProcessor(payment)

    private fun inferPaymentProcessor(payment: Payment): ProcessorType? {
        if (payment.method != PaymentMethod.CARD) return null

        // Prefer explicit backend processor label when available.
        val normalizedProcessor = payment.processor?.trim()?.uppercase()
        when {
            normalizedProcessor?.contains("BLUMON") == true -> return ProcessorType.BLUMON
            normalizedProcessor?.contains("MENTA") == true -> return ProcessorType.BLUMON
            normalizedProcessor?.contains("ANGEL") == true -> return ProcessorType.ANGELPAY
            normalizedProcessor?.contains("B4BIT") == true -> return ProcessorType.ANGELPAY
        }

        val current = currentProcessorType()
        val currentSerial = (secureStorage.getSerialNumber() ?: TerminalConfig.serialNumber)
            .trim()
            .uppercase()
        val paymentSerial = payment.deviceSerialNumber
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.isNotBlank() }

        // In Nexgo builds, payments originally processed on PAX/Blumon terminals
        // (mixed-hardware venues, or historical payments from before Nexgo deployment)
        // MUST be classified as BLUMON so `getRefundAvailability` blocks refund
        // attempts on the wrong hardware (Blumon refunds require CancelIcc against
        // the PAX SDK, which doesn't run on Nexgo).
        //
        // The reliable Blumon-only signal is `blumonOperationNumber` — Blumon assigns
        // those, AngelPay doesn't. `blumonSerialNumber` is NOT a reliable signal: it
        // gets populated even on non-Blumon flows (legacy field reuse to record the
        // device that processed the payment, regardless of processor).
        if (current == ProcessorType.ANGELPAY) {
            if (payment.blumonOperationNumber != null) {
                return ProcessorType.BLUMON
            }
            return ProcessorType.ANGELPAY
        }

        // In PAX builds, keep Blumon fallback based on operation number.
        if (payment.blumonOperationNumber != null) return ProcessorType.BLUMON
        return current
    }

    /**
     * Where this payment's refund would have to be processed, from the
     * perspective of the TPV the user is currently looking at.
     *
     * Display contract on the payment list card (see [PaymentsScreen]):
     * - [RefundLocation.Here] → silent (no badge — happy path, this TPV can refund)
     * - [RefundLocation.OtherProcessor] → orange warning badge "↗ Reembolsa en PAX/Nexgo"
     * - [RefundLocation.OtherDevice] → orange warning badge "↗ Otro dispositivo"
     * - [RefundLocation.NotApplicable] → silent (cash, refund row, already
     *   refunded, failed/pending — the card already conveys this via other
     *   badges or has no refund affordance at all)
     *
     * Decoupled from [getRefundAvailability]: that one gates the actual
     * refund button (and folds in permission checks). This one is purely
     * about WHERE the refund lives, regardless of permission — useful for
     * cashiers/waiters who need to know to escalate to an admin on the
     * right device.
     */
    fun getRefundLocation(payment: Payment): RefundLocation {
        // Inapplicable cases — the card already conveys these states via
        // other badges (or refund simply doesn't apply).
        if (payment.isRefund) return RefundLocation.NotApplicable
        if (payment.isFullyRefunded) return RefundLocation.NotApplicable
        if (payment.method == PaymentMethod.CASH) return RefundLocation.NotApplicable
        if (payment.status != PaymentStatus.COMPLETED) return RefundLocation.NotApplicable

        val currentProcessor = currentProcessorType()
        val paymentProcessor = inferPaymentProcessor(payment)

        // Different processor → operator must use the other terminal type.
        if (paymentProcessor != null && paymentProcessor != currentProcessor) {
            return RefundLocation.OtherProcessor(paymentProcessor)
        }

        // Same processor — check whether it's the same physical device.
        val currentSerial = (secureStorage.getSerialNumber() ?: TerminalConfig.serialNumber).trim()
        val paymentDeviceSerial = payment.deviceSerialNumber?.trim()
        if (paymentDeviceSerial?.isNotBlank() == true &&
            currentSerial.isNotBlank() &&
            !paymentDeviceSerial.equals(currentSerial, ignoreCase = true)
        ) {
            return RefundLocation.OtherDevice(paymentDeviceSerial)
        }

        return RefundLocation.Here
    }

    // ══════════════════════════════════════════════════════════════════════
    // PRIVATE METHODS
    // ══════════════════════════════════════════════════════════════════════

    /**
     * UI-only: Collapse refund entries into their original payment to avoid duplicates in history.
     *
     * Rules:
     * - If a refund matches an original payment (by orderId or orderNumber), hide the refund row.
     * - Aggregate refunded amounts into the original payment if backend didn't provide it.
     * - Keep unmatched refunds visible (safety net).
     */
    private fun mergeRefundsForDisplay(todos: List<Payment>): List<Payment> {
        // 🔴 25-sep (PAX de pruebas): un reembolso FALLIDO no devolvió nada — no se suma ni se muestra. Antes contaba igual y
        // el pago quedaba «Reembolsado» sin poderse reembolsar de verdad ($254 VISA tras anular en Avoqado un reembolso que
        // Blumon nunca hizo). Un reembolso PENDIENTE sí cuenta: mientras está en curso no debe abrirse otro.
        // Las páginas pueden solaparse mientras entran pagos nuevos; cada pago conserva su identidad.
        fun refundKey(payment: Payment): String? = payment.orderId ?: payment.orderNumber

        val payments = todos.associateBy { it.id }.values.filterNot { it.isRefund && it.status == PaymentStatus.FAILED }
        pendingRefundOrders = payments.filter { it.isRefund && it.status == PaymentStatus.PENDING }.mapNotNull(::refundKey).toSet()
        if (payments.none { it.isRefund }) return payments
        val originalsByKey = payments.filterNot { it.isRefund }.mapNotNull { payment -> refundKey(payment)?.let { it to payment } }.groupBy({ it.first }, { it.second })

        val refundedByKey = mutableMapOf<String, BigDecimal>()
        payments.filter { it.isRefund && it.status == PaymentStatus.COMPLETED }.forEach { refund ->
            val key = refundKey(refund) ?: return@forEach
            val amount = refund.totalAmount.abs()
            refundedByKey[key] = (refundedByKey[key] ?: BigDecimal.ZERO) + amount
        }

        val updatedById = mutableMapOf<String, Payment>()
        payments.filterNot { it.isRefund }.forEach { payment ->
            val key = refundKey(payment) ?: return@forEach
            val aggregatedRefund = refundedByKey[key] ?: return@forEach
            val existingRefunded = payment.refundedAmount
            if (existingRefunded == null && originalsByKey[key]?.size != 1) return@forEach
            val mergedRefunded = existingRefunded ?: aggregatedRefund
            val isFullyRefunded = payment.isFullyRefunded || mergedRefunded >= payment.totalAmount
            updatedById[payment.id] = payment.copy(
                refundedAmount = mergedRefunded,
                isFullyRefunded = isFullyRefunded
            )
        }

        val result = mutableListOf<Payment>()
        payments.forEach { payment ->
            if (payment.isRefund) {
                val key = refundKey(payment)
                val originals = originalsByKey[key]
                val hasOriginal = payment.status == PaymentStatus.COMPLETED && originals != null &&
                    (originals.size == 1 || originals.all { it.refundedAmount != null })
                if (hasOriginal) return@forEach
                result += payment
            } else {
                result += updatedById[payment.id] ?: payment
            }
        }
        return result
    }

    /**
     * Get date range based on selected filter
     */
    private fun getDateRange(): Pair<Instant, Instant> {
        val now = Instant.now()
        val fromDate = when (_filterDateRange.value) {
            DateRangeFilter.LAST_7_DAYS -> now.minus(7, ChronoUnit.DAYS)
            DateRangeFilter.LAST_30_DAYS -> now.minus(30, ChronoUnit.DAYS)
            DateRangeFilter.LAST_90_DAYS -> now.minus(90, ChronoUnit.DAYS)
            DateRangeFilter.ALL_TIME -> Instant.EPOCH  // Beginning of time
        }
        return Pair(fromDate, now)
    }
}

/**
 * Payments Screen State
 *
 * Sealed class representing all possible states of the payments screen.
 */
sealed class PaymentsState {
    /**
     * Loading initial payments
     */
    data object Loading : PaymentsState()

    /**
     * Successfully loaded payments
     */
    data class Success(
        val payments: List<Payment>,
        val hasMore: Boolean,
        val currentPage: Int,
        val totalPages: Int,
        val totalCount: Int
    ) : PaymentsState()

    /**
     * Loading more payments (pagination)
     */
    data class LoadingMore(
        val payments: List<Payment>,
        val currentPage: Int,
        val totalPages: Int,
        val totalCount: Int
    ) : PaymentsState()

    /**
     * Error loading payments
     */
    data class Error(
        val message: String
    ) : PaymentsState()
}

/**
 * Date Range Filter Options
 */
enum class DateRangeFilter(val label: String) {
    LAST_7_DAYS("Últimos 7 días"),
    LAST_30_DAYS("Últimos 30 días"),
    LAST_90_DAYS("Últimos 90 días"),
    ALL_TIME("Todo el tiempo")
}

/**
 * Print Mode Options for Payment History
 */
enum class PaymentPrintMode {
    /** Print one receipt per payment */
    INDIVIDUAL,
    /** Print all payments in one summary receipt */
    SUMMARY
}
