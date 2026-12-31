package com.jaac.avoqado_tpv.core.presentation.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.TableRestaurant
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.domain.events.VenueStatusEvent
import com.jaac.avoqado_tpv.core.presentation.components.PosInfoDialog
import com.jaac.avoqado_tpv.core.presentation.components.ActionButton
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir
import com.jaac.avoqado_tpv.features.cuentas.presentation.TextosDeCuentas
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoBrandLoader
import com.jaac.avoqado_tpv.core.presentation.components.StaticActionButtonGrid
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoDialog
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoLoadingOverlay
import com.jaac.avoqado_tpv.core.presentation.components.consumirToques
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoPullToRefresh
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.components.SalesGoalsPager
import com.jaac.avoqado_tpv.core.presentation.components.LocalResponsiveSizes
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveSizes
import com.jaac.avoqado_tpv.core.presentation.components.SettingsBottomSheet
import com.jaac.avoqado_tpv.core.presentation.components.ConnectionBannerHost
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.presentation.viewmodels.HomeViewModel
import com.jaac.avoqado_tpv.features.authentication.domain.models.StaffRole
import com.jaac.avoqado_tpv.features.authentication.domain.models.VenueStatus
import com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
import com.jaac.avoqado_tpv.features.payment.domain.hayLectorQueEsperar
import com.jaac.avoqado_tpv.features.payment.domain.inicioEsperaAlLector
import com.jaac.avoqado_tpv.features.payment.domain.model.shouldShowTablesTile
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.permissions.di.PermissionsEntryPoint
import com.jaac.avoqado_tpv.features.plan.domain.model.PlanFeatureCatalog
import com.jaac.avoqado_tpv.features.plan.domain.model.PlanTier
import com.jaac.avoqado_tpv.features.plan.domain.model.allowsFeature
import com.jaac.avoqado_tpv.features.remote_command.presentation.LockScreenOverlay
import com.jaac.avoqado_tpv.features.remote_command.presentation.MaintenanceOverlay
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import com.jaac.avoqado_tpv.features.shift.presentation.CachedShiftInfo
import com.jaac.avoqado_tpv.features.shift.presentation.turnoPermiteVender
import com.jaac.avoqado_tpv.features.modules.domain.model.ModuleSalesGoal
import com.jaac.avoqado_tpv.core.presentation.components.AvisoDeLaChecada
import com.jaac.avoqado_tpv.core.presentation.components.TimeclockStatusCard
import com.jaac.avoqado_tpv.features.messaging.presentation.TpvMessageUiModel
import com.jaac.avoqado_tpv.features.timeclock.data.Asistencia
import dagger.hilt.android.EntryPointAccessors
import java.math.BigDecimal

/** Llave del botón de turnos de caja: la lógica filtra por esto, nunca por su texto. */
private const val BOTON_TURNOS_DE_CAJA = "shifts"

/**
 * Home Screen (Welcome Screen)
 *
 * Main dashboard after successful login.
 * Shows personalized greeting and action button grid for quick access to features.
 *
 * Features:
 * - Personalized greeting: "Hola, [Staff Name]"
 * - Shift status banner (tap to navigate to Shifts screen)
 * - 3-column grid of action buttons (enabled and future placeholders)
 * - Settings modal for user management (logout, config, help)
 *
 * @param modifier Modifier for customization
 * @param onStartPaymentWithAmount Navigate to payment with amount (opens rating screen)
 * @param onNavigateToShifts Navigate to Shifts screen
 * @param onLogout Logout callback
 * @param viewModel HomeViewModel for staff info and logout logic
 * @param shiftViewModel ShiftViewModel for shift status
 */
@Composable
fun WelcomeScreen(
    modifier: Modifier = Modifier,
    onStartPaymentWithAmount: (String) -> Unit = {},  // ✅ Keep modal for first-time flow
    onNavigateToShifts: () -> Unit = {},
    onNavigateToTables: () -> Unit = {},  // 🪑 Mesas (Plan C, Task 6) — restaurant mode entry point
    onNavigateToCheckout: () -> Unit = {},  // 🆕 Unified Checkout (Cobrar) — additive rollout
    estadoDeFolios: EstadoDeFolios = EstadoDeFolios(),  // «Pedidos por pagar» (lo decide el vigía)
    onNavigateToFolios: () -> Unit = {},
    cuentasPorSubir: List<CuentaPorSubir> = emptyList(),  // «Pagar después» que siguen en la terminal
    onNavigateToCuentas: () -> Unit = {},
    onNavigateToReports: () -> Unit = {},
    onNavigateToPayments: () -> Unit = {},  // ⭐ NEW: Navigate to Payments screen
    onNavigateToSupport: () -> Unit = {},  // ⭐ NEW: Navigate to Support screen
    onNavigateToSettings: () -> Unit = {},  // ⚙️ Navigate to Settings screen
    onNavigateToSelfUpdate: () -> Unit = {},  // 🔄 Navigate to Self-Update screen
    onNavigateToSuperAdmin: () -> Unit = {},
    onNavigateToSerializedSale: () -> Unit = {},  // 📱 Telecom: Vender flow (barcode → price → payment)
    onNavigateToInventoryRegister: () -> Unit = {},  // 📦 Telecom: Alta de productos flow
    onNavigateToMySales: () -> Unit = {},  // 📊 Telecom: My sales history
    onNavigateToMyCommissions: () -> Unit = {},  // 💰 Telecom: My commissions
    onNavigateToMisSims: () -> Unit = {},  // 📱 Telecom: SIM custody inbox
    onChecar: (accion: String, turno: String) -> Unit = { _, _ -> },  // ⏱ Al reloj checador, con el turno que se vio
    onNavigateToMessages: () -> Unit = {},  // 📨 Navigate to Messages screen
    onNavigateToTrainings: () -> Unit = {},  // 🎓 Navigate to Trainings screen
    onNavigateToPendingVerifications: () -> Unit = {},  // 📸 Navigate to Pending Verifications
    onRefreshConnection: () -> Unit = {},
    onLogout: () -> Unit = {},
    isDarkMode: Boolean = false,
    onDarkModeToggle: () -> Unit = {},
    messageHistory: List<TpvMessageUiModel> = emptyList(),
    isLoadingMessageHistory: Boolean = false,
    onMessageClick: (TpvMessageUiModel) -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
    shiftViewModel: com.jaac.avoqado_tpv.features.shift.presentation.ShiftViewModel = hiltViewModel()
) {
    // Staff info from ViewModel
    val staffName by viewModel.staffName.collectAsStateWithLifecycle()
    val clockInTime by viewModel.clockInTime.collectAsStateWithLifecycle()

    // Shift state from ShiftViewModel
    val shiftState by shiftViewModel.state.collectAsStateWithLifecycle()
    val currentShift = when (val state = shiftState) {
        is com.jaac.avoqado_tpv.features.shift.presentation.ShiftState.ShiftActive -> state.shift
        is com.jaac.avoqado_tpv.features.shift.presentation.ShiftState.ShiftClosed -> state.shift
        else -> null
    }

    // Offline state for shift status banner (Square/Toast prevention pattern)
    val isOffline by shiftViewModel.isOffline.collectAsStateWithLifecycle()
    val cachedShiftInfo by shiftViewModel.cachedShiftInfo.collectAsStateWithLifecycle()
    val localCaja by shiftViewModel.localCaja.collectAsStateWithLifecycle()

    // Initial loading state (shows overlay during post-login sync)
    val isInitialLoading by shiftViewModel.isInitialLoading.collectAsStateWithLifecycle()

    // 📸 Pending verifications count for non-blocking proof-of-sale
    val pendingVerificationsCount by viewModel.pendingVerificationsCount.collectAsStateWithLifecycle()

    // ═══════════════════════════════════════════════════════════════════════════
    // REMOTE COMMAND STATE (Lock & Maintenance)
    // ═══════════════════════════════════════════════════════════════════════════
    val isLocked by viewModel.lockScreenManager.isLocked.collectAsStateWithLifecycle()
    val lockReason by viewModel.lockScreenManager.lockReason.collectAsStateWithLifecycle()
    val lockMessage by viewModel.lockScreenManager.lockMessage.collectAsStateWithLifecycle()
    val lockedBy by viewModel.lockScreenManager.lockedBy.collectAsStateWithLifecycle()

    val isInMaintenance by viewModel.maintenanceManager.isInMaintenance.collectAsStateWithLifecycle()
    val maintenanceReason by viewModel.maintenanceManager.maintenanceReason.collectAsStateWithLifecycle()
    val maintenanceInitiatedBy by viewModel.maintenanceManager.initiatedBy.collectAsStateWithLifecycle()

    // ═══════════════════════════════════════════════════════════════════════════
    // BLUMON SDK INITIALIZATION STATE
    // ═══════════════════════════════════════════════════════════════════════════
    val isBlumonInitializing by viewModel.isBlumonInitializing.collectAsStateWithLifecycle()
    val isBlumonReady by viewModel.isBlumonReady.collectAsStateWithLifecycle()
    val cuentasDePago by viewModel.cuentasDePago.collectAsStateWithLifecycle(initialValue = null)
    val blumonInitError by viewModel.blumonInitError.collectAsStateWithLifecycle()
    val blumonInitElapsedSeconds by viewModel.blumonInitElapsedSeconds.collectAsStateWithLifecycle()

    // ═══════════════════════════════════════════════════════════════════════════
    // VENUE STATUS (for mid-session detection)
    // ═══════════════════════════════════════════════════════════════════════════
    val venueStatus by viewModel.venueStatus.collectAsStateWithLifecycle()

    // State for venue status dialogs
    var showVenueSuspendedDialog by remember { mutableStateOf(false) }
    var showVenueClosedDialog by remember { mutableStateOf(false) }

    // Sales goals from HomeViewModel (for progress bar display)
    val salesGoals by viewModel.salesGoals.collectAsStateWithLifecycle()

    // ⏱ Attendance state from HomeViewModel (for timeclock card + button gating)
    val asistencia by viewModel.asistencia.collectAsStateWithLifecycle()
    val requireClockInToLogin by viewModel.requireClockInToLogin.collectAsStateWithLifecycle()
    val isAttendanceLoading by viewModel.isAttendanceLoading.collectAsStateWithLifecycle()

    // Pull-to-refresh state (combined from both ViewModels)
    val homeIsRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val shiftIsRefreshing by shiftViewModel.isRefreshing.collectAsStateWithLifecycle()
    val isRefreshing = homeIsRefreshing || shiftIsRefreshing

    // [PERF] Composition tracking
    LaunchedEffect(Unit) {
        timber.log.Timber.d("[PERF] WelcomeScreen COMPOSED at ${android.os.SystemClock.elapsedRealtime()}ms")
    }

    // Observe venue status events
    androidx.compose.runtime.LaunchedEffect(Unit) {
        viewModel.venueStatusEvents.collect { event ->
            when (event) {
                is VenueStatusEvent.VenueSuspended -> {
                    showVenueSuspendedDialog = true
                }
                is VenueStatusEvent.VenueClosed -> {
                    showVenueClosedDialog = true
                }
                is VenueStatusEvent.VenueActivated -> {
                    // Could show a success toast/snackbar
                }
                is VenueStatusEvent.StatusChanged -> {
                    // Status changed but still operational - no action needed
                }
            }
        }
    }

    // Refresh sales goals + attendance when WelcomeScreen resumes
    // (e.g., after completing a payment or returning from TimeclockScreen).
    // Skip first resume since HomeViewModel.init{} already fetches on startup.
    // NOTE: refreshPendingVerifications() runs on EVERY resume (including first)
    // because the composable may be re-created on navigation back, resetting isFirstResume.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var isFirstResume = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // Always refresh pending verifications (lightweight, no delay needed)
                viewModel.refreshPendingVerifications()
                // 🔴 29-sep (N86): la caja se recarga en TODO resume. Al volver de un cobro la pantalla se vuelve a crear, así
                // que ese «primer» resume ES el regreso, y la tarjeta del turno se quedaba en $0 hasta reiniciar la app.
                shiftViewModel.loadCurrentShift()
                if (isFirstResume) {
                    isFirstResume = false
                } else {
                    viewModel.refreshSalesGoal()
                    viewModel.refreshAttendance()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    AsistenciaAlDia(viewModel::ponerAlDiaLaAsistencia)

    // Main content
    WelcomeScreenContent(
        modifier = modifier,
        staffName = staffName,
        clockInTime = clockInTime,
        currentShift = currentShift,
        cajaNegada = (shiftState as? com.jaac.avoqado_tpv.features.shift.presentation.ShiftState.Error)?.sePuedeAbrirAqui(isOffline) == false,
        isOffline = isOffline,
        cachedShiftInfo = cachedShiftInfo.takeUnless { localCaja != null },
        localCaja = localCaja,
        venueStatus = venueStatus,  // 📊 Pass venue status for banner
        salesGoals = salesGoals,  // 🎯 Pass sales goals for progress pager
        isRefreshing = isRefreshing,
        onRefresh = {
            viewModel.refreshDashboard()
            shiftViewModel.refresh()
            onRefreshConnection()
        },
        onStartPaymentWithAmount = onStartPaymentWithAmount,  // ✅ Modal flow for first-time
        onNavigateToShifts = onNavigateToShifts,
        onNavigateToTables = onNavigateToTables,  // 🪑 Pass Mesas navigation
        onNavigateToCheckout = onNavigateToCheckout,  // 🆕 Pass Checkout navigation
        estadoDeFolios = estadoDeFolios,
        onNavigateToFolios = onNavigateToFolios,
        cuentasPorSubir = cuentasPorSubir,
        onNavigateToCuentas = onNavigateToCuentas,
        onNavigateToReports = onNavigateToReports,
        onNavigateToPayments = onNavigateToPayments,  // ⭐ NEW: Pass payments navigation
        onNavigateToSupport = onNavigateToSupport,  // ⭐ NEW: Pass support navigation
        onNavigateToSettings = onNavigateToSettings,  // ⚙️ Pass settings navigation
        onNavigateToSelfUpdate = onNavigateToSelfUpdate,  // 🔄 Pass self-update navigation
        onNavigateToSuperAdmin = onNavigateToSuperAdmin,
        onNavigateToSerializedSale = onNavigateToSerializedSale,  // 📱 Telecom: Vender
        onNavigateToInventoryRegister = onNavigateToInventoryRegister,  // 📦 Telecom: Alta
        onNavigateToMySales = onNavigateToMySales,  // 📊 Telecom: Mis Ventas
        onNavigateToMyCommissions = onNavigateToMyCommissions,  // 💰 Telecom: Mis Comisiones
        onNavigateToMisSims = onNavigateToMisSims,  // 📱 Telecom: Mis SIMs
        asistencia = asistencia,
        requireClockInToLogin = requireClockInToLogin,
        isAttendanceLoading = isAttendanceLoading,
        onChecar = onChecar,
        alPreguntarPorLaChecada = viewModel::ponerAlDiaLasFotos,
        zonaDelNegocio = viewModel.zonaDelNegocio,
        onAvisoLeido = viewModel::entendido,
        onNavigateToMessages = onNavigateToMessages,
        onNavigateToTrainings = onNavigateToTrainings,
        pendingVerificationsCount = pendingVerificationsCount,
        onNavigateToPendingVerifications = onNavigateToPendingVerifications,
        messageHistory = messageHistory,
        isLoadingMessageHistory = isLoadingMessageHistory,
        onMessageClick = onMessageClick,
        onLogout = {
            viewModel.logout()
            onLogout()
        },
        isDarkMode = isDarkMode,
        onDarkModeToggle = onDarkModeToggle
    )

    // ═══════════════════════════════════════════════════════════════════════════
    // BLUMON SDK INITIALIZATION OVERLAY
    // Shows loader while SDK initializes, blocks user from proceeding to payment
    // Progressive warnings: 0-15s normal, 15-30s slow hint, 30s+ warning + cancel
    // ═══════════════════════════════════════════════════════════════════════════
    val shouldBlockForBlumon = inicioEsperaAlLector(
        hayLectorBlumon = hayLectorQueEsperar(BuildConfig.ENABLE_PAX_SDK, cuentasDePago),
        lectorPendiente = isBlumonInitializing || blumonInitError != null || !isBlumonReady,
        sinConexion = isOffline,
    )

    if (shouldBlockForBlumon) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.7f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { /* Block clicks while SDK is not ready */ },
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .padding(32.dp)
                    .fillMaxWidth(0.85f),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(
                    modifier = Modifier
                        .padding(24.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (isBlumonInitializing || blumonInitError == null) {
                        // Loading state with progressive warnings
                        AvoqadoBrandLoader(size = 72.dp)
                        Text(
                            text = "Preparando sistema de pagos...",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )

                        // Progressive message based on elapsed time
                        val subtitleText = when {
                            blumonInitElapsedSeconds >= 30 ->
                                "Esto está tomando más de lo normal. Verifica tu conexión a internet."
                            blumonInitElapsedSeconds >= 15 ->
                                "Esto puede tardar un poco en conexiones lentas"
                            else ->
                                "Espera un momento mientras se configura la terminal"
                        }
                        val subtitleColor = if (blumonInitElapsedSeconds >= 30)
                            MaterialTheme.colorScheme.error
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant

                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = subtitleColor,
                            textAlign = TextAlign.Center
                        )

                        // Cancel button after 30s
                        if (blumonInitElapsedSeconds >= 30) {
                            OutlinedButton(
                                onClick = { viewModel.cancelBlumonInit() },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Text("Cancelar")
                            }
                        }
                    } else if (blumonInitError != null) {
                        // Error state
                        Text(
                            text = "Error de Inicialización",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = blumonInitError!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = { viewModel.retryBlumonInit() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Reintentar")
                        }
                    }
                }
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // INITIAL SYNC LOADING OVERLAY
    // Shows during post-login sync to prevent user from seeing intermediate states
    // ═══════════════════════════════════════════════════════════════════════════
    if (isInitialLoading) {
        AvoqadoLoadingOverlay(message = "Sincronizando terminal...", modifier = Modifier.consumirToques())
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // NOTE: Lock and Maintenance overlays moved to MainActivity (root level)
    // This ensures they cover ALL screens, not just WelcomeScreen
    // See: MainActivity.kt setContent {} block
    // ═══════════════════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════════════════
    // VENUE STATUS DIALOGS
    // Shown when venue becomes suspended or closed mid-session
    // ═══════════════════════════════════════════════════════════════════════════

    // Venue Suspended Dialog
    if (showVenueSuspendedDialog) {
        AvoqadoDialog(
            title = "Sucursal suspendida",
            message = "Esta sucursal ha sido suspendida.\n\n" +
                "No es posible continuar operando hasta que se resuelva la situación.\n\n" +
                "Contacta al administrador para más información.",
            icon = Icons.Default.Warning,
            confirmText = "Entendido",
            onDismiss = { },  // Cannot dismiss
            onConfirm = {
                showVenueSuspendedDialog = false
                viewModel.forceLogoutDueToVenueStatus()
                onLogout()
            }
        )
    }

    // Venue Closed Dialog
    if (showVenueClosedDialog) {
        AvoqadoDialog(
            title = "Sucursal cerrada",
            message = "Esta sucursal ha sido cerrada permanentemente.\n\n" +
                "No es posible continuar operando.\n\n" +
                "Contacta al administrador para más información.",
            icon = Icons.Default.Block,
            confirmText = "Entendido",
            onDismiss = { },  // Cannot dismiss
            onConfirm = {
                showVenueClosedDialog = false
                viewModel.forceLogoutDueToVenueStatus()
                onLogout()
            }
        )
    }
}

/**
 * Welcome Screen Content
 *
 * Stateless UI component that can be previewed without ViewModel.
 *
 * @param modifier Modifier for customization
 * @param staffName Staff member's name for greeting
 * @param clockInTime Clock-in time or null if not clocked in
 * @param currentShift Current active shift (null if no shift open)
 * @param cajaNegada El servidor contestó que no (4xx) al preguntar por la caja: la misma decisión con que Caja no ofrece abrirla
 * @param isOffline Whether device is offline
 * @param cachedShiftInfo Cached shift info for offline display
 * @param onStartPaymentWithAmount Navigate to payment with amount
 * @param onNavigateToShifts Navigate to Shifts screen
 * @param onLogout Logout callback
 */
@Composable
internal fun WelcomeScreenContent(
    modifier: Modifier = Modifier,
    staffName: String,
    clockInTime: String?,
    currentShift: Shift?,
    cajaNegada: Boolean = false,
    isOffline: Boolean = false,
    cachedShiftInfo: CachedShiftInfo? = null,
    localCaja: com.jaac.avoqado_tpv.features.shift.presentation.CajaLocalPresentation? = null,
    venueStatus: VenueStatus = VenueStatus.ACTIVE,  // 📊 Venue status for banner
    salesGoals: List<ModuleSalesGoal> = emptyList(),  // 🎯 Sales goals from backend
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    onStartPaymentWithAmount: (String) -> Unit,  // ✅ Modal flow (first-time)
    onNavigateToShifts: () -> Unit,
    onNavigateToTables: () -> Unit = {},  // 🪑 Mesas (Plan C, Task 6)
    onNavigateToCheckout: () -> Unit = {},  // 🆕 Unified Checkout (Cobrar)
    estadoDeFolios: EstadoDeFolios = EstadoDeFolios(),
    onNavigateToFolios: () -> Unit = {},
    cuentasPorSubir: List<CuentaPorSubir> = emptyList(),
    onNavigateToCuentas: () -> Unit = {},
    onNavigateToReports: () -> Unit,
    onNavigateToPayments: () -> Unit,  // ⭐ NEW: Navigate to Payments screen
    onNavigateToSupport: () -> Unit,  // ⭐ NEW: Navigate to Support screen
    onNavigateToSettings: () -> Unit,  // ⚙️ Navigate to Settings screen
    onNavigateToSelfUpdate: () -> Unit = {},  // 🔄 Navigate to Self-Update screen
    onNavigateToSuperAdmin: () -> Unit,
    onNavigateToSerializedSale: () -> Unit = {},  // 📱 Telecom: Vender flow
    onNavigateToInventoryRegister: () -> Unit = {},  // 📦 Telecom: Alta de productos
    onNavigateToMySales: () -> Unit = {},  // 📊 Telecom: My sales history
    onNavigateToMyCommissions: () -> Unit = {},  // 💰 Telecom: My commissions
    onNavigateToMisSims: () -> Unit = {},  // 📱 Telecom: SIM custody inbox
    asistencia: Asistencia = Asistencia(null),  // ⏱ Lo que la terminal sabe de su turno
    requireClockInToLogin: Boolean = false,  // ⏱ Whether clock-in is required
    isAttendanceLoading: Boolean = false,  // ⏱ Loading state for attendance
    onChecar: (accion: String, turno: String) -> Unit = { _, _ -> },
    alPreguntarPorLaChecada: suspend () -> Unit = {},
    zonaDelNegocio: java.time.ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO,
    onAvisoLeido: (llave: String) -> Unit = {},
    onNavigateToMessages: () -> Unit = {},  // 📨 Navigate to Messages screen
    onNavigateToTrainings: () -> Unit = {},  // 🎓 Navigate to Trainings screen
    pendingVerificationsCount: Int = 0,  // 📸 Pending proof-of-sale verifications
    onNavigateToPendingVerifications: () -> Unit = {},  // 📸 Navigate to pending verifications
    messageHistory: List<TpvMessageUiModel> = emptyList(),  // 📨 Message inbox history
    isLoadingMessageHistory: Boolean = false,  // 📨 Loading state for history
    onMessageClick: (TpvMessageUiModel) -> Unit = {},  // 📨 Open message dialog
    onLogout: () -> Unit,
    isDarkMode: Boolean = false,
    onDarkModeToggle: () -> Unit = {},
) {
    // ══════════════════════════════════════════════════════════════════════
    // STATE
    // ══════════════════════════════════════════════════════════════════════

    // 🔐 Get current user's role from SecureStorage for authorization checks
    val context = LocalContext.current
    val secureStorage = remember { SecureStorage(context) }
    val currentUserRole = remember { secureStorage.getRole() }

    // 🔐 Get permissions repository, kiosk mode manager, and modules repository via EntryPoint
    val hiltEntryPoint = remember {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            PermissionsEntryPoint::class.java
        )
    }
    val permissionsRepository = remember { hiltEntryPoint.permissionsRepository() }
    val kioskModeManager = remember { hiltEntryPoint.kioskModeManager() }
    val modulesRepository = remember { hiltEntryPoint.modulesRepository() }
    val tpvSettingsRepository = remember { hiltEntryPoint.tpvSettingsRepository() }
    val planManager = remember { hiltEntryPoint.planManager() }

    // 👑 Plan-tier gating (fail open — null plan info ⇒ nothing is locked).
    // SERIALIZED_INVENTORY product registration ("Alta de Productos") requires
    // Plan Premium. Exempt venues (grandfathered legacy like PlayTelecom,
    // demo) are never gated — allowsFeature() returns true for them.
    val planInfo by planManager.planInfo.collectAsStateWithLifecycle()
    val serializedInventoryPlanLocked =
        !planInfo.allowsFeature(PlanFeatureCatalog.SERIALIZED_INVENTORY)
    // Mesas tile — PRO+ with a visible teaser (spec D-1): a FREE venue sees
    // the tile disabled with a "Plan Pro" badge instead of it disappearing.
    val tablesPlanLocked = !planInfo.allowsFeature(PlanFeatureCatalog.TABLE_SERVICE)

    // 📱 Check for simplified order flow (telecom/serialized inventory mode)
    // Use StateFlow so changes (e.g., on logout) trigger recomposition
    val currentModules by modulesRepository.modules.collectAsStateWithLifecycle()
    val serializedInventoryModule = currentModules
        .find { it.moduleCode == ModulesRepository.MODULE_SERIALIZED_INVENTORY }
    val serializedInventoryConfig = serializedInventoryModule?.config
    val isSimplifiedMode = serializedInventoryConfig?.ui?.simplifiedOrderFlow == true
    // Plan §3.2 — "Mis SIMs" tile only for venues with SERIALIZED_INVENTORY enabled.
    val isSerializedInventoryMode = serializedInventoryModule?.active == true

    // 📦 Check if user has serialized inventory permissions
    var hasInventoryRegisterPermission by remember { mutableStateOf(false) }
    var hasInventorySellPermission by remember { mutableStateOf(false) }
    // Distinct from `:sell` — the Mis SIMs inbox is about accepting/rejecting
    // custody, not about selling. Gate with the canonical custody permission
    // so non-promoter roles that happen to have :sell don't see the tile.
    var hasSimCustodyAcceptPermission by remember { mutableStateOf(false) }
    // 💰 Cash Out (Mis Comisiones) — promoter self-service commission withdrawal.
    var hasCashOutPermission by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val result = permissionsRepository.getPermissions(forceRefresh = false)
        val permissions = result.getOrNull()
        hasInventoryRegisterPermission = permissions?.contains("serialized-inventory:create") ?: false
        hasInventorySellPermission = permissions?.contains("serialized-inventory:sell") ?: false
        hasSimCustodyAcceptPermission = permissions?.contains("tpv-sim-custody:accept") ?: false
        hasCashOutPermission = permissions?.contains("cash-out:view_own") ?: false
    }

    // 🥝 Kiosk mode state
    val isKioskModeEnabled by kioskModeManager.isKioskMode.collectAsStateWithLifecycle()

    // ⚙️ TPV Settings (for kioskModeAvailable check)
    val tpvSettings by tpvSettingsRepository.settings.collectAsStateWithLifecycle()
    val isShiftSystemEnabled = tpvSettings.enableShifts // en vivo: una copia aparte se quedaba vieja (hz:ce2d6088:D1)

    // 🔐 Check if user has permission to access Settings (and Kiosk Mode)
    var hasSettingsAccess by remember { mutableStateOf(false) }
    // D8 (hz:1d10e3f9:D8): sin «Cobrar», «Pago rápido» sale en gris con la razón (antes pedía la tarjeta y el registro rebotaba).
    // Codex r2 #5: arranca con la lista guardada; si no, «Pago rápido» se veía activo mientras bajaba la nueva.
    var sinPermisoDeCobrar by remember {
        mutableStateOf(com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar.motivo(permissionsRepository.ultimaListaGuardada()))
    }
    val sucursalSuspendida = com.jaac.avoqado_tpv.features.permissions.presentation.rememberMotivoDeSucursalSuspendida()
    // hz:ce2d6088:D1: para la franja sin internet. Sin lista conocida no se invita: al abrir también pide un permiso confirmado.
    var puedeAbrirCaja by remember { mutableStateOf(permissionsRepository.ultimaListaGuardada()?.contains("tpv-shifts:create") == true) }
    LaunchedEffect(Unit) {
        val result = permissionsRepository.getPermissions(forceRefresh = true) // Force refresh to ensure fresh permissions
        val permissions = result.getOrNull()
        sinPermisoDeCobrar = com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar.motivo(permissions)
        puedeAbrirCaja = permissions?.contains("tpv-shifts:create") == true
        hasSettingsAccess = permissions?.contains("tpv-terminal:settings") ?: false
        timber.log.Timber.i("🔐 [Settings] User role: $currentUserRole, hasSettingsAccess: $hasSettingsAccess, permissions count: ${permissions?.size ?: 0}")
        if (!hasSettingsAccess && permissions != null) {
            timber.log.Timber.w("🔐 [Settings] Missing tpv-terminal:settings. TPV permissions: ${permissions.filter { it.startsWith("tpv") }}")
        }
    }

    // Modal states
    var showAmountBottomSheet by remember { mutableStateOf(false) }
    var showSettingsModal by remember { mutableStateOf(false) }
    var showRestartConfirmDialog by remember { mutableStateOf(false) }
    var showPosInfoDialog by rememberSaveable { mutableStateOf(false) }
    val editingHome = showAmountBottomSheet || showSettingsModal || showRestartConfirmDialog || showPosInfoDialog
    androidx.compose.runtime.DisposableEffect(editingHome) {
        val window = com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutionWindow
        if (editingHome) window.reserveAction()
        onDispose { if (editingHome) window.endAction() }
    }


    // ══════════════════════════════════════════════════════════════════════
    // ACTION BUTTONS CONFIGURATION
    // ══════════════════════════════════════════════════════════════════════

    // ⭐ Check if shift is open for payment processing (Square/Toast pattern)
    // Sin conexión vale el último turno abierto que ESTE aparato confirmó (N86, 23-sep-2026: arrancar
    // sin servidor decía «Sin turno de caja» y apagaba Cobrar con la caja abierta y guardada).
    val hasOpenShift = turnoPermiteVender(currentShift, isOffline, cachedShiftInfo)
    val canOperate = hasOpenShift || !isShiftSystemEnabled // Unlock if disabled
    // También sin conexión: la caja se abre en el aparato y sube sola (hz:ce2d6088:D1).
    // null = no se le invita: el servidor ya dijo que no, o los ajustes de la sucursal nunca bajaron y sin ellos la apertura se rechaza.
    val faltanLosAjustes = remember(isOffline, tpvSettings) { tpvSettingsRepository.faltanLosAjustes() }
    val abrirAqui = puedeAbrirCaja.takeUnless { cajaNegada || faltanLosAjustes }
    val motivoSinTurno = if (isOffline && abrirAqui == null) "Sin conexión" else "Abre la caja primero"

    // ⏱ Attendance gating: require clock-in before operational buttons
    val currentTimeEntry = asistencia.turno
    val motivoSinEntrada = motivoDeAsistencia(currentTimeEntry?.status, requireClockInToLogin, leyendo = isAttendanceLoading)
    val canWork = motivoSinEntrada == null

    // 📱 Get module labels for simplified mode
    val moduleLabels = serializedInventoryConfig?.labels

    // Build action buttons based on mode (simplified for telecom vs normal)
    val actionButtons = if (isSimplifiedMode) {
        // ════════════════════════════════════════════════════════════════════
        // 📱 SIMPLIFIED MODE (Telecom/Serialized Inventory)
        // Only shows: "Vender" + "Alta de Productos" (if permission) + Soporte
        // ════════════════════════════════════════════════════════════════════
        timber.log.Timber.d("📱 WelcomeScreen: Simplified mode enabled, hasInventoryPermission=$hasInventoryRegisterPermission")
        mutableListOf<ActionButton>().apply {
            // Primary action: Vender (barcode → price → payment)
            add(
                ActionButton(
                    icon = Icons.Default.QrCodeScanner,
                    label = "Vender",
                    enabled = canWork,
                    badge = motivoSinEntrada,
                    onClick = onNavigateToSerializedSale
                )
            )

            // Secondary action: Alta de Productos (inventory registration)
            // Only shown if user has serialized-inventory:register permission.
            // 👑 Plan gate: SERIALIZED_INVENTORY requires Plan Premium — the
            // tile stays VISIBLE as a teaser (disabled + "Plan Premium" badge,
            // same pattern as other disabled tiles). Exempt venues
            // (PlayTelecom/demo) are never locked. Fail open: no plan info ⇒
            // not locked, behaves as today.
            if (hasInventoryRegisterPermission) {
                add(
                    ActionButton(
                        icon = Icons.Default.Inventory2,
                        label = moduleLabels?.register ?: "Alta de Productos",
                        enabled = canWork && !serializedInventoryPlanLocked,
                        badge = when {
                            serializedInventoryPlanLocked ->
                                "Plan ${PlanTier.PREMIUM.displayName}"
                            !canWork -> motivoSinEntrada
                            else -> null
                        },
                        onClick = onNavigateToInventoryRegister
                    )
                )
            }

            // 📊 Mis Ventas — promoter's sales history
            // Shown if user has serialized-inventory:sell permission
            if (hasInventorySellPermission) {
                add(
                    ActionButton(
                        icon = Icons.Default.Receipt,
                        label = "Mis Ventas",
                        enabled = true,
                        onClick = onNavigateToMySales
                    )
                )
            }

            // 💰 Mis Comisiones — promoter's cash-out balance + same-day withdrawal
            // Founder's gate: appears wherever serialized inventory is on + cash-out:view_own
            if (isSerializedInventoryMode && hasCashOutPermission) {
                add(
                    ActionButton(
                        icon = Icons.Default.Payments,
                        label = "Mis Comisiones",
                        enabled = true,
                        onClick = onNavigateToMyCommissions
                    )
                )
            }

            // 📱 Mis SIMs — promoter's SIM custody inbox (plan §3)
            // Asana explicitly states: "En la TPV, el PROMOTOR hace click en
            // una nueva sección de Mis SIMs". The tile is WAITER-only.
            // Gated by:
            //   1. SERIALIZED_INVENTORY module enabled for the venue
            //   2. Staff role is WAITER (the Promotor in PlayTelecom)
            //   3. `tpv-sim-custody:accept` permission (defense in depth)
            //
            // Non-WAITER staff (MANAGER Supervisor, CASHIER, etc.) never see
            // the tile even if they have the permission — they operate from
            // the Dashboard web, not TPV. Edge case: a Supervisor that must
            // temporarily sell can still accept via the deep-link from
            // "Vender SIM" when the backend returns SIM_NOT_ACCEPTED.
            if (
                isSerializedInventoryMode &&
                currentUserRole == StaffRole.WAITER &&
                hasSimCustodyAcceptPermission
            ) {
                add(
                    ActionButton(
                        icon = Icons.Default.SimCard,
                        label = "Mis SIMs",
                        enabled = true,
                        onClick = onNavigateToMisSims
                    )
                )
            }

            // 📨 Mensajes — navigates to full Messages screen (controlled by tpvSettings)
            if (tpvSettings.showMessages) {
                val pendingMessageCount = messageHistory.count {
                    it.deliveryStatus == "PENDING" || it.deliveryStatus == "DELIVERED"
                }
                add(
                    ActionButton(
                        icon = Icons.Default.Email,
                        label = "Mensajes",
                        enabled = true,
                        badge = if (pendingMessageCount > 0) "$pendingMessageCount" else null,
                        onClick = onNavigateToMessages
                    )
                )
            }

            // 🎓 Entrenamientos — step-by-step training modules (controlled by tpvSettings)
            if (tpvSettings.showTrainings) {
                add(
                    ActionButton(
                        icon = Icons.Default.School,
                        label = "Entrenamientos",
                        enabled = true,
                        onClick = onNavigateToTrainings
                    )
                )
            }

            // Support always available
            add(
                ActionButton(
                    icon = Icons.AutoMirrored.Filled.Help,
                    label = "Soporte",
                    enabled = true,
                    onClick = onNavigateToSupport
                )
            )

            // 🔐 SuperAdmin button — always visible for SUPERADMIN role, regardless of mode
            if (currentUserRole == StaffRole.SUPERADMIN) {
                add(
                    ActionButton(
                        icon = Icons.Default.AdminPanelSettings,
                        label = "SuperAdmin",
                        enabled = true,
                        onClick = onNavigateToSuperAdmin
                    )
                )
            }
        }
    } else {
        // ════════════════════════════════════════════════════════════════════
        // 📦 NORMAL MODE (Restaurant/Retail)
        // Full feature set: Pago rápido, Mesas, Cobrar, Reportes, Turnos, Pagos, Soporte
        // Visibility of "Pago rápido" controlled by tpvSettings («Órdenes» se quitó: D34)
        // ════════════════════════════════════════════════════════════════════
        val allButtons = mutableListOf<ActionButton>()

        // ✅ "Pago rápido" - controlled by tpvSettings.showQuickPayment
        if (tpvSettings.showQuickPayment) {
            val quickPayEnabled = canOperate && canWork && sinPermisoDeCobrar == null && sucursalSuspendida == null
            val quickPayBadge = when {
                sucursalSuspendida != null -> com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar.INSIGNIA_SUSPENDIDA
                sinPermisoDeCobrar != null -> com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar.INSIGNIA
                !canWork -> motivoSinEntrada
                !canOperate -> motivoSinTurno
                else -> null
            }
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.CreditCard,
                    label = "Pago rápido",
                    enabled = quickPayEnabled,
                    badge = quickPayBadge,
                    onClick = { showAmountBottomSheet = true }
                )
            )
        }

        // 🪑 "Mesas" — restaurant mode tile (Mesas module, `features/tables/`).
        // Takes the slot where the legacy "Órdenes" sat (removed 20-nov, D34),
        // gated by shouldShowTablesTile, not a raw tpvSettings read. Task 6 built `TablesScreen`, so
        // the tile now actually navigates — gated the SAME way as Pago rápido/Cobrar
        // (shift open + clocked in) since it's the same class of operational
        // work. Plan lock (D-1: PRO+ with visible teaser) keeps the tile
        // disabled+badged rather than navigating to an upsell screen — no
        // client has an upsell flow yet (workspace CLAUDE.md: only the
        // dashboard enforces tiers today), so this mirrors the existing
        // `serializedInventoryPlanLocked` pattern above instead of inventing one.
        if (shouldShowTablesTile(tpvSettings)) {
            val tablesEnabled = !tablesPlanLocked && canOperate && canWork
            val tablesBadge = when {
                tablesPlanLocked -> "Plan Pro"
                !canWork -> motivoSinEntrada
                !canOperate -> motivoSinTurno
                else -> null
            }
            allButtons.add(
                ActionButton(
                    icon = Icons.Outlined.TableRestaurant,
                    label = "Mesas",
                    enabled = tablesEnabled,
                    badge = tablesBadge,
                    onClick = onNavigateToTables
                )
            )
        }

        // «Órdenes» se quitó de la terminal (D34, founder 20-nov): «para ordering se usa Mesas y Cobrar».

        // 🆕 "Cobrar" — unified Checkout (Phase 2 of refactor/home/tpv).
        // Runs in parallel with "Pago rápido".
        // Once validated in production, those two get removed in a separate ola.
        if (tpvSettings.showCheckout) {
            val checkoutEnabled = canOperate && canWork
            val checkoutBadge = when {
                !canWork -> motivoSinEntrada
                !canOperate -> motivoSinTurno
                else -> null
            }
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.PointOfSale,
                    label = "Cobrar",
                    enabled = checkoutEnabled,
                    badge = checkoutBadge,
                    onClick = onNavigateToCheckout
                )
            )
            // hz:0e9fdf20:D11: siempre junto a «Cobrar» y sin número: sin tablet ni computadora, aquí se cobra la cita que ya llegó.
            // hz:ec8ddb18:D3: sólo cuenta las de «Pagar después» que siguen en la terminal.
            allButtons.add(
                ActionButton(
                    icon = Icons.AutoMirrored.Filled.ReceiptLong,
                    label = "Cuentas por cobrar",
                    enabled = checkoutEnabled,
                    badge = checkoutBadge,
                    subtitle = TextosDeCuentas.enElInicio(cuentasPorSubir),
                    subtitleIsWarning = cuentasPorSubir.any { it.estado != CuentaPorSubir.Estado.POR_SUBIR },
                    onClick = onNavigateToCuentas
                )
            )
        }

        // «Pedidos por pagar» (tienda híbrida): junto a «Cobrar», con su misma condición. Sólo pinta lo que decide el vigía.
        recuadroPorPagar(estadoDeFolios, canOperate, motivoSinEntrada, motivoSinTurno)?.let { r ->
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.Receipt,
                    label = "Pedidos por pagar",
                    enabled = r.habilitado,
                    badge = r.badge,
                    subtitle = r.subtitulo,
                    subtitleIsWarning = r.subtituloEsAviso,
                    subtitleMaxLines = r.renglonesDelSubtitulo,
                    onClick = onNavigateToFolios
                )
            )
        }

        // Conditionally visible buttons (controlled by tpvSettings)
        if (tpvSettings.showReports) {
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.BarChart,
                    label = "Reportes",
                    enabled = true,
                    onClick = onNavigateToReports
                )
            )
        }

        // Turnos — always visible (controlled separately by isShiftSystemEnabled)
        allButtons.add(
            ActionButton(
                icon = Icons.Default.Schedule,
                // «Caja», no «Turnos de caja»: glosario de un mismo nombre (hz:abdd85a0:D2, 12-dic).
                label = "Caja",
                id = BOTON_TURNOS_DE_CAJA,
                enabled = true,
                onClick = onNavigateToShifts
            )
        )

        if (tpvSettings.showPayments) {
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.Receipt,
                    label = "Pagos",
                    enabled = true,
                    onClick = onNavigateToPayments
                )
            )
        }

        if (tpvSettings.showSupport) {
            allButtons.add(
                ActionButton(
                    icon = Icons.AutoMirrored.Filled.Help,
                    label = "Soporte",
                    enabled = true,
                    onClick = onNavigateToSupport
                )
            )
        }

        // 📨 Mensajes — navigates to full Messages screen (controlled by tpvSettings)
        if (tpvSettings.showMessages) {
            val pendingMessageCount = messageHistory.count {
                it.deliveryStatus == "PENDING" || it.deliveryStatus == "DELIVERED"
            }
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.Email,
                    label = "Mensajes",
                    enabled = true,
                    badge = if (pendingMessageCount > 0) "$pendingMessageCount" else null,
                    onClick = onNavigateToMessages
                )
            )
        }

        // 🎓 Entrenamientos — step-by-step training modules (controlled by tpvSettings)
        if (tpvSettings.showTrainings) {
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.School,
                    label = "Entrenamientos",
                    enabled = true,
                    onClick = onNavigateToTrainings
                )
            )
        }

        // 🔐 AUTHORIZATION-BASED FILTERING (normal mode only)
        // Add SuperAdmin button ONLY if user has SUPERADMIN role
        if (currentUserRole == StaffRole.SUPERADMIN) {
            allButtons.add(
                ActionButton(
                    icon = Icons.Default.AdminPanelSettings,
                    label = "SuperAdmin",
                    enabled = true,
                    onClick = onNavigateToSuperAdmin
                )
            )
        }

        // Se recorta por ID, no por el texto: renombrar el botón no puede dejarlo colado en un
        // venue con los turnos APAGADOS (ver ActionButton.id).
        if (!isShiftSystemEnabled) {
            allButtons.removeAll { it.id == BOTON_TURNOS_DE_CAJA }
        }

        allButtons
    }

    // ══════════════════════════════════════════════════════════════════════
    // UI
    // ══════════════════════════════════════════════════════════════════════

    Scaffold(
        topBar = {
            AvoqadoTopBar(
                title = "Hola, $staffName",
                onSettingsClick = { showSettingsModal = true }
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Explicitly use constraints from scope to avoid "unused scope" error                  │
            val sizes = ResponsiveSizes.calculate(this.maxHeight, this.maxWidth)
            CompositionLocalProvider(LocalResponsiveSizes provides sizes) {
                AvoqadoPullToRefresh(
                    isRefreshing = isRefreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize()
                ) {
                    // verticalScroll makes the entire content area scrollable,
                    // which allows pullToRefresh to detect drag gestures anywhere
                    // (not just on the button grid). For 6-8 buttons, non-lazy
                    // rendering via StaticActionButtonGrid has zero perf impact.
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    ) {

                        // F-3: single owner of the top strip (ConnectionBannerHost) —
                        // replaces the old pair of independent calls (ShiftStatusBanner
                        // here in-flow + VenueStatusBanner as an absolute TopCenter
                        // overlay further down in this same Box) that could literally
                        // draw on top of each other. See ConnectionBannerHost kdoc.
                        // Hidden in simplified mode when module config disables shifts —
                        // same gate the old ShiftStatusBanner call used; VenueStatusBanner
                        // still shows regardless (never depended on this flag).
                        val moduleEnableShifts = serializedInventoryConfig?.ui?.enableShifts ?: true
                        val shouldShowShiftBanner = isShiftSystemEnabled && moduleEnableShifts && !isSimplifiedMode
                        ConnectionBannerHost(
                            offline = isOffline,
                            venueStatus = venueStatus,
                            shift = currentShift,
                            cachedShiftInfo = cachedShiftInfo,
                            localCaja = localCaja,
                            puedeAbrirCaja = abrirAqui,
                            showShiftBanner = shouldShowShiftBanner,
                            onShiftClick = onNavigateToShifts,
                            zona = zonaDelNegocio,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // ═══════════════════════════════════════════════════════════════
                        // TIMECLOCK STATUS CARD
                        // Shows attendance status: clock-in/out, elapsed time
                        // Visible when requireClockInToLogin is enabled OR user has an entry without clock-out
                        // ═══════════════════════════════════════════════════════════════
                        asistencia.aviso?.let { aviso -> AvisoDeLaChecada(aviso.texto, onEntendido = { onAvisoLeido(aviso.llave) }) }
                        if (requireClockInToLogin || asistencia.tieneTurno) {
                            TimeclockStatusCard(
                                asistencia = asistencia,
                                isLoading = isAttendanceLoading,
                                onChecar = onChecar,
                                zona = zonaDelNegocio,
                                alPreguntar = alPreguntarPorLaChecada
                            )
                        }

                        // ═══════════════════════════════════════════════════════════════
                        // PENDING VERIFICATIONS CARD
                        // Shows count of sales missing proof-of-sale photos
                        // Visible only when SERIALIZED_INVENTORY mode has pending items
                        // ═══════════════════════════════════════════════════════════════
                        if (pendingVerificationsCount > 0) {
                            PendingVerificationsCard(
                                count = pendingVerificationsCount,
                                onClick = onNavigateToPendingVerifications
                            )
                        }

                        // ═══════════════════════════════════════════════════════════════
                        // SALES GOALS PAGER
                        // Shows progress toward sales goals in a horizontal pager.
                        // Uses salesGoals from HomeViewModel (fetched from backend).
                        // Falls back to module config if no backend goals (legacy support).
                        // ═══════════════════════════════════════════════════════════════
                        val effectiveGoals = salesGoals.ifEmpty {
                            listOfNotNull(serializedInventoryConfig?.salesGoal)
                        }
                        if (tpvSettings.showGoals && effectiveGoals.isNotEmpty()) {
                            SalesGoalsPager(
                                salesGoals = effectiveGoals,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }

                        // Action button grid (non-lazy, compatible with verticalScroll)
                        StaticActionButtonGrid(
                            buttons = actionButtons,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Card(
                            onClick = { showPosInfoDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PointOfSale,
                                    contentDescription = null,
                                    modifier = Modifier.size(32.dp)
                                )
                                Text(
                                    text = "Contrata punto de venta",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                        }
                    }
                }
            }
            // VenueStatusBanner no longer floats here as a separate TopCenter overlay —
            // ConnectionBannerHost above (top of the scrollable Column) is now the single
            // owner of this screen's top strip and renders it when venue status wins
            // priority. See ConnectionBannerHost kdoc for why the old overlay was a bug.
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // MODALS
    // ══════════════════════════════════════════════════════════════════════

    // Amount input overlay (first-time payment flow)
    // ⚡ Performance: Uses in-composition overlay instead of Dialog (72% faster on 1GB RAM)
    com.jaac.avoqado_tpv.core.presentation.components.AmountInputBottomSheet(
        visible = showAmountBottomSheet,
        onDismiss = { showAmountBottomSheet = false },
        onConfirm = { amount ->
            showAmountBottomSheet = false
            onStartPaymentWithAmount(amount)
        }
    )

    // Settings bottom sheet (new user management modal)
    if (showSettingsModal) {
        SettingsBottomSheet(
            onDismiss = { showSettingsModal = false },
            onLogout = {
                showSettingsModal = false
                onLogout()
            },
            onRestartApp = {
                showSettingsModal = false
                showRestartConfirmDialog = true  // Show confirmation dialog
            },
            // 🔐 Only show Settings option if user has permission
            onSettings = if (hasSettingsAccess) {
                {
                    showSettingsModal = false
                    onNavigateToSettings()
                }
            } else null,
            onHelp = null, // Disabled - future feature
            // 🥝 Kiosk Mode Toggle - same permission as Settings
            // kioskModeAvailable: controlled from dashboard TpvSettings (shows/hides the toggle)
            // isKioskModeEnabled: local state (whether kiosk mode is currently active)
            kioskModeAvailable = com.jaac.avoqado_tpv.core.data.manager.MODO_KIOSCO_DISPONIBLE && tpvSettings.kioskModeEnabled,
            isKioskModeEnabled = isKioskModeEnabled,
            onKioskModeToggle = if (hasSettingsAccess) {
                {
                    showSettingsModal = false
                    val venueId = secureStorage.getVenueId()
                    if (venueId != null) {
                        if (isKioskModeEnabled) {
                            // Exit kiosk mode
                            kioskModeManager.exitKioskMode()
                        } else {
                            // Enter kiosk mode
                            kioskModeManager.enterKioskMode(venueId)
                        }
                    }
                }
            } else null,
            isDarkMode = isDarkMode,
            onDarkModeToggle = { onDarkModeToggle() },
            onCheckForUpdates = {
                showSettingsModal = false
                onNavigateToSelfUpdate()
            }
        )
    }

    if (showPosInfoDialog) {
        PosInfoDialog(onDismiss = { showPosInfoDialog = false })
    }

    // Restart app confirmation dialog
    if (showRestartConfirmDialog) {
        val context = LocalContext.current

        AvoqadoDialog(
            title = "Reiniciar Aplicación",
            message = "¿Estás seguro de que deseas reiniciar la aplicación?\n\n" +
                    "La app se cerrará y volverá a abrir desde el inicio.",
            icon = Icons.Outlined.RestartAlt,
            confirmText = "Reiniciar",
            dismissText = "Cancelar",
            onDismiss = { showRestartConfirmDialog = false },
            onConfirm = {
                showRestartConfirmDialog = false
                restartApp(context)
            }
        )
    }

}

/**
 * Restart the app completely (Toast/Square pattern)
 *
 * This kills the current process and restarts the app from scratch.
 * - Clears all in-memory state (ViewModels, Singletons, caches)
 * - Preserves persistent storage (Room DB, SecureStorage)
 * - User will go through Splash → Login (if token expired) → Home
 *
 * @param context Android context to get package manager
 */
private fun restartApp(context: Context) {
    val packageManager = context.packageManager
    val intent = packageManager.getLaunchIntentForPackage(context.packageName)
    val componentName = intent?.component

    val mainIntent = Intent.makeRestartActivityTask(componentName)
    context.startActivity(mainIntent)

    // Kill the current process
    Runtime.getRuntime().exit(0)
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 600, heightDp = 1024, name = "PAX A80 (Portrait)")
@Composable
private fun WelcomeScreenPreview() {
    AvoqadoTheme {
        WelcomeScreenContent(
            staffName = "Juan Pérez",
            clockInTime = null,
            currentShift = null,
            isRefreshing = false,
            onRefresh = {},
            onStartPaymentWithAmount = {},
            onNavigateToShifts = {},
            onNavigateToReports = {},
            onNavigateToPayments = {},
            onNavigateToSupport = {},
            onNavigateToSettings = {},
            onNavigateToSuperAdmin = {},
            onLogout = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 720, heightDp = 1280, name = "PAX A920 (Portrait)")
@Composable
private fun WelcomeScreenPreviewLarge() {
    AvoqadoTheme {
        WelcomeScreenContent(
            staffName = "María González",
            clockInTime = "Desde las 09:00",
            currentShift = null,
            isRefreshing = false,
            onRefresh = {},
            onStartPaymentWithAmount = {},
            onNavigateToShifts = {},
            onNavigateToReports = {},
            onNavigateToPayments = {},
            onNavigateToSupport = {},
            onNavigateToSettings = {},
            onNavigateToSuperAdmin = {},
            onLogout = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 600, heightDp = 1024, name = "With Active Shift")
@Composable
private fun WelcomeScreenWithActiveShiftPreview() {
    AvoqadoTheme {
        WelcomeScreenContent(
            staffName = "Juan Pérez",
            clockInTime = null,
            isRefreshing = false,
            onRefresh = {},
            currentShift = Shift(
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
            onStartPaymentWithAmount = {},
            onNavigateToShifts = {},
            onNavigateToReports = {},
            onNavigateToPayments = {},
            onNavigateToSupport = {},
            onNavigateToSettings = {},
            onNavigateToSuperAdmin = {},
            onLogout = {}
        )
    }
}

// ═══════════════════════════════════════════════════════════════════════════════
// PENDING VERIFICATIONS CARD
// Shows count of sales with missing proof-of-sale photos (SERIALIZED_INVENTORY)
// ═══════════════════════════════════════════════════════════════════════════════

@Composable
private fun PendingVerificationsCard(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.avoqadoColors.statusInfo.copy(alpha = 0.12f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.avoqadoColors.statusInfo.copy(alpha = 0.2f),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.avoqadoColors.statusInfo
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "En revisión por administración",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "$count venta${if (count != 1) "s" else ""} en revisión",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Ver ventas en revisión",
                tint = MaterialTheme.avoqadoColors.statusInfo,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
