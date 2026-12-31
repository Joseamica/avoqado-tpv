package com.jaac.avoqado_tpv.core.presentation.navigation

import com.jaac.avoqado_tpv.core.remotepayment.AvisoDeCobrosPendientes
import com.jaac.avoqado_tpv.core.remotepayment.rejectRemotePaymentBeforeAuthorization
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import android.content.Context
import android.widget.Toast
import com.blumonpay.pax.utils.AppManager
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoLoadingOverlay
import com.jaac.avoqado_tpv.core.presentation.components.consumirToques
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoBrandLoader
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.components.VenueStatusBanner
import com.jaac.avoqado_tpv.core.presentation.screens.FastPaymentEntryScreen
import com.jaac.avoqado_tpv.core.presentation.screens.avisoDePagadosEnLinea
import com.jaac.avoqado_tpv.core.presentation.screens.avisoDeSaldoSinConfirmar
import com.jaac.avoqado_tpv.core.presentation.screens.AvisoDePagados
import com.jaac.avoqado_tpv.core.presentation.screens.avisoALaVista
import com.jaac.avoqado_tpv.core.presentation.screens.avisoDeComandasSinSalir
import com.jaac.avoqado_tpv.features.authentication.domain.models.VenueStatus
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.presentation.TextosPorPagar
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateProvider
import com.jaac.avoqado_tpv.core.presentation.screens.WelcomeScreen
import com.jaac.avoqado_tpv.features.checkout.presentation.CheckoutScreen
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.core.session.SessionEvent
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.HeartbeatScheduler
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.core.util.PromoterLocationScheduler
import com.jaac.avoqado_tpv.features.activation.presentation.ActivationScreen
import com.jaac.avoqado_tpv.features.authentication.presentation.LoginScreen
import com.jaac.avoqado_tpv.features.activation.presentation.ActivationState
import com.jaac.avoqado_tpv.features.activation.presentation.ActivationViewModel
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRepository
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import com.jaac.avoqado_tpv.features.payment.domain.cobrarSaltaElLector
import com.jaac.avoqado_tpv.features.payment.domain.hayLectorQueEsperar
import com.jaac.avoqado_tpv.features.payment.domain.rutaDePagoEsperaAlLector
import com.jaac.avoqado_tpv.features.payment.domain.yaCobro
import com.jaac.avoqado_tpv.features.payment.domain.tarjetaSinRed
import com.jaac.avoqado_tpv.features.payment.presentation.PaymentScreen
import com.jaac.avoqado_tpv.features.payment.presentation.PaymentViewModel
import com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos
import com.jaac.avoqado_tpv.features.ordering.domain.TableRepository
import com.jaac.avoqado_tpv.features.tables.presentation.SISTEMA_DE_PAGOS_NO_SE_PREPARO
import com.jaac.avoqado_tpv.features.tables.presentation.TableCheckoutScreen
import com.jaac.avoqado_tpv.features.tables.presentation.TableMenuScreen
import com.jaac.avoqado_tpv.features.tables.presentation.TableOrderScreen
import com.jaac.avoqado_tpv.features.tables.presentation.TablesScreen
import com.jaac.avoqado_tpv.features.timeclock.presentation.TimeclockScreen
import com.jaac.avoqado_tpv.features.serialized_sale.presentation.SerializedSaleScreen
import com.jaac.avoqado_tpv.features.serialized_sale.presentation.MySalesScreen
import com.jaac.avoqado_tpv.features.serialized_inventory.presentation.SerializedInventoryScreen
import com.jaac.avoqado_tpv.features.self_update.domain.UpdateRequestManager
import com.jaac.avoqado_tpv.features.self_update.domain.UpdateRequestState
import com.jaac.avoqado_tpv.features.self_update.presentation.UpdateRequestDialog
import com.jaac.avoqado_tpv.features.messaging.presentation.TpvMessageViewModel
import com.jaac.avoqado_tpv.features.messaging.presentation.components.TpvMessageDialog
import com.jaac.avoqado_tpv.features.payment.presentation.split.SplitByProductScreen
import com.jaac.avoqado_tpv.features.payment.presentation.split.SplitByPersonScreen
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.refund.domain.otroReembolsoDelCobro
import com.jaac.avoqado_tpv.features.refund.presentation.ImportePedido
import com.jaac.avoqado_tpv.features.refund.presentation.RefundConfirmationScreen
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import androidx.navigation.NavType
import androidx.navigation.navArgument
import timber.log.Timber
import java.time.Instant
import java.math.BigDecimal
import java.math.RoundingMode
// SafeNavigationHelper for preventing black screen from rapid back clicks
import com.jaac.avoqado_tpv.core.presentation.navigation.safePopBackStack

/**
 * EntryPoint for accessing dependencies in AppNavigation
 *
 * Required because AppNavigation is not a ViewModel and cannot use @Inject directly.
 * EntryPoints allow access to Hilt-provided dependencies from non-injected classes.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AppNavigationEntryPoint {
    fun tableRepository(): TableRepository
    fun kioskModeManager(): com.jaac.avoqado_tpv.core.data.manager.KioskModeManager
    fun printerManager(): com.jaac.avoqado_tpv.core.printer.PrinterManager
    fun paymentApiService(): com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
    fun modulesRepository(): com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
    fun apiDelArranque(): com.jaac.avoqado_tpv.core.data.network.ApiDelArranque
    fun initializationManager(): com.jaac.avoqado_tpv.features.payment.data.InitializationManager
    fun updateRequestManager(): UpdateRequestManager
    fun remotePaymentCoordinator(): com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCoordinator
    fun paymentAttemptLedger(): com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
    fun declaracionDesdeElAviso(): com.jaac.avoqado_tpv.features.payment.data.ledger.DeclaracionDesdeElAviso
    fun socketManager(): com.jaac.avoqado_tpv.core.data.realtime.SocketManager
    fun vigiaDeFolios(): com.jaac.avoqado_tpv.features.onlineorders.data.VigiaDeFolios
    fun cuentasPorSubir(): com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorSubir
    fun cobroConSaldo(): com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoRepository
    fun recordAngelPayRefundUseCase(): com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordAngelPayRefundUseCase
    fun refundQueueRepository(): com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
    fun paymentRepository(): com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
    fun paymentStateProvider(): com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateProvider
    fun commandExecutor(): com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutor
    // D661 (ronda 4): el bloqueo y el mantenimiento de la app; bajo sus velos no sale la banda de pagados en línea.
    fun lockScreenManager(): com.jaac.avoqado_tpv.core.data.manager.LockScreenManager
    fun maintenanceManager(): com.jaac.avoqado_tpv.core.data.manager.MaintenanceManager
    fun connectionStateManager(): com.jaac.avoqado_tpv.core.util.ConnectionStateManager
    fun tpvSettingsRepository(): com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
    fun retiroDeVentaSinCobro(): com.jaac.avoqado_tpv.features.checkout.data.RetiroDeVentaSinCobro

    // 🛡️ A5 — AngelPay refunds must resolve the merchant that OWNS the original
    // payment and authenticate as ITS AngelPay account before refunding.
    // Resolved LAZILY inside the Nexgo-only refund branch (never on PAX flavors).
    fun merchantRepository(): com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
    fun angelPayAuthRepository(): com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRepository

    // 🪑 Mesas (Plan C, Task 8) — liberar la mesa tras un cobro con TARJETA
    // completado. Card payment navega FUERA de TableCheckoutScreen hacia
    // "Cobrar" (Payment/AngelPayPayment), así que ningún ViewModel de Mesas
    // sigue vivo para reaccionar al éxito — esta es la única costura que sí
    // puede, porque vive en el mismo Composable que decide a dónde ir
    // después. Nunca se usa para EFECTIVO (ese camino nunca sale de
    // TableCheckoutViewModel, ver su KDoc).
    fun tablesRepository(): com.jaac.avoqado_tpv.features.tables.data.TablesRepository
    fun tableSession(): com.jaac.avoqado_tpv.features.tables.data.TableSession
    fun autorizacionDeGerente(): com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
}

/**
 * 🛡️ A5 (2026-07-15) — Make sure the AngelPay SDK session belongs to the merchant
 * that OWNS the payment we're about to refund, BEFORE any money moves.
 *
 * **The bug:** the Nexgo refund branch called `processSdkRefund()` directly — it never
 * resolved the payment's merchant and never called `switchAccount()` (which until now
 * was only reachable from `CommandExecutor`). So a refund ran against whatever AngelPay
 * session happened to be active. On a venue with several AngelPay logins that means the
 * refund is looked up (and charged back) on the WRONG account. `MerchantAccount
 * .angelpayUserAccountId` exists exactly for this and is already honored when CHARGING
 * (`AngelPayPaymentViewModel.selectMerchant`) — this reuses that same pattern.
 *
 * **FAIL-CLOSED:** any failure to identify the owner, or to switch to its account,
 * returns `failure` and the caller must NOT refund. Refunding on an unverified session
 * is worse than not refunding: the money leaves the wrong merchant's account.
 *
 * @return `success` when the SDK is authenticated as the payment's owner (or the switch
 *   was provably unnecessary); `failure` with a cashier-readable Spanish message otherwise.
 */
private suspend fun ensureAngelPayRefundAccount(
    merchantRepository: MerchantRepository,
    angelPayAuthRepository: AngelPayAuthRepository,
    merchantAccountId: String,
): Result<Unit> {
    if (merchantAccountId.isBlank()) {
        return Result.failure(
            IllegalStateException(
                "Este pago no tiene merchant asociado — no se puede reembolsar desde la terminal. " +
                    "No se reembolsó nada. Contacta a soporte.",
            ),
        )
    }

    // Self-heal before failing closed: the merchant list can still be the offline
    // fallback (network was down at startup). Fallback rows carry no backend CUID,
    // so the owner lookup below would miss and we'd block a refund that is actually
    // fine. Same self-heal spirit as `AngelPayAuthRepository.switchAccount`.
    if (merchantRepository.isUsingFallback()) {
        Timber.w("🔶 [AngelPay Refund] Merchant list is FALLBACK — refreshing before resolving the payment's owner")
        merchantRepository.refreshMerchants()
    }

    val owner = merchantRepository.getActiveMerchants().first().firstOrNull { account ->
        // Match ONLY on the backend CUID — never OR-ed with serialNumber. AngelPay
        // merchants map to serialNumber = "" (TerminalConfigMapper), so a serial-based
        // match would happily bind a blank serial to the WRONG merchant.
        !account.merchantAccountId.isNullOrBlank() && account.merchantAccountId == merchantAccountId
    }

    if (owner == null) {
        Timber.e("🔶 [AngelPay Refund] No merchant matches merchantAccountId=%s — refusing to refund", merchantAccountId)
        return Result.failure(
            IllegalStateException(
                "No se encontró el merchant dueño de este pago. No se reembolsó nada. Contacta a soporte.",
            ),
        )
    }

    val targetAccountId = owner.angelpayUserAccountId
    if (targetAccountId.isNullOrBlank()) {
        // Legacy / un-backfilled row. The ORIGINAL sale was itself charged without an
        // account switch (selectMerchant skips the switch when this is null), so the
        // active session IS the one that took the money. Mirror the charge path rather
        // than fail-closed here — otherwise single-AngelPay-account venues, where this
        // field is routinely null, would lose refunds entirely.
        Timber.w(
            "🔶 [AngelPay Refund] Merchant %s has no angelpayUserAccountId — refunding on the current session (legacy single-account behavior)",
            owner.displayName,
        )
        return Result.success(Unit)
    }

    val currentAccountId = angelPayAuthRepository.getCurrentAngelPayAccountId()
    if (targetAccountId == currentAccountId) {
        Timber.i("🔶 [AngelPay Refund] Session already on the payment's owner account ($targetAccountId) — no switch needed")
        return Result.success(Unit)
    }

    // NOTE: unlike `selectMerchant` (which skips the switch when currentAccountId is
    // null), we ALSO switch when there is no live session. For money going OUT we want
    // the owner's account proven, not assumed via whatever default `ensureAuthenticated`
    // would pick.
    Timber.tag("AngelPayAuth").i(
        "refund: switching AngelPay session $currentAccountId → $targetAccountId (merchant ${owner.displayName})",
    )
    return angelPayAuthRepository.switchAccount(targetAccountId).fold(
        onSuccess = { Result.success(Unit) },
        onFailure = { err ->
            Timber.e(err, "🔶 [AngelPay Refund] switchAccount FAILED — refusing to refund on the wrong account")
            Result.failure(
                IllegalStateException(
                    "No se pudo cambiar a la cuenta AngelPay del pago original: " +
                        "${err.message ?: "error desconocido"}. No se reembolsó nada.",
                    err,
                ),
            )
        },
    )
}

/**
 * 🔔 D661 (Ruling 19 · 67 · 68 · 69): los avisos de la tienda en línea arriba de la app, sólo donde la cajera puede verlos
 * ([avisoALaVista]; la misma regla con la que el vigía se anuncia como «puedo avisar»). La banda de «Pedido pagado en línea · ábrelo
 * para cobrar» lleva a «Pedidos por pagar»; sin turno o sin entrada sólo dice por dónde se entra. Debajo, UNA banda con las comandas que
 * no salieron ([EstadoDeFolios.comandasSinSalir]), con «Entendido». Lleva su propio reloj (cada 15 s) para que una copia que envejece se
 * quite sola, y en el cobro con tarjeta mira cada 250 ms si hay una venta en curso (esas banderas no avisan). Ronda 4: con la app
 * bloqueada o en mantenimiento ([bloqueo], [mantenimiento]) no sale ninguna: sus velos son translúcidos y dejan ver la app de abajo.
 */
@Composable
private fun AvisosDeLaTienda(
    estado: StateFlow<EstadoDeFolios>,
    ruta: String?,
    cobro: PaymentStateProvider,
    bloqueo: StateFlow<Boolean>,
    mantenimiento: StateFlow<Boolean>,
    onVer: () -> Unit,
    onEntendido: (List<String>) -> Unit,
) {
    val folios by estado.collectAsStateWithLifecycle()
    val ahoraMs by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(15_000)
            value = System.currentTimeMillis()
        }
    }
    val ventaEnCurso by produceState(false, ruta) {
        while (ruta in NavRoute.RUTAS_DEL_COBRO_CON_TARJETA) {
            value = cobro.isChargeAttemptActive() || cobro.isCharging()
            delay(250)
        }
        value = false
    }
    val bloqueada by bloqueo.collectAsStateWithLifecycle()
    val enMantenimiento by mantenimiento.collectAsStateWithLifecycle()
    val aLaVista = avisoALaVista(ruta, ventaEnCurso, bloqueada = bloqueada, mantenimiento = enMantenimiento)
    avisoDePagadosEnLinea(folios, ahoraMs, aLaVista)?.let { BandaDePagadosEnLinea(it, onVer) }
    if (aLaVista) {
        val comandas = folios.comandasSinSalir
        avisoDeComandasSinSalir(comandas)?.let { texto -> BandaDeComandaSinSalir(texto) { onEntendido(comandas.map { it.orderId }) } }
    }
}

/** Ruling 67: sin turno o sin entrada, la banda sólo informa (nunca entra a «Pedidos por pagar» saltándose las puertas del Inicio). */
@Composable
private fun BandaDePagadosEnLinea(aviso: AvisoDePagados, onVer: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = if (aviso.llevaAPorPagar) Modifier.fillMaxWidth().clickable(onClick = onVer) else Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = aviso.texto,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            if (aviso.llevaAPorPagar) TextButton(onClick = onVer) { Text(TextosPorPagar.VER) }
        }
    }
}

/** Ruling 69: sólo «Entendido» la quita (tocar la banda no hace nada: que no se vaya por un roce). */
@Composable
private fun BandaDeComandaSinSalir(texto: String, onEntendido: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = texto,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            TextButton(onClick = onEntendido) { Text(TextosPorPagar.ENTENDIDO) }
        }
    }
}

/** D12: un cobro con saldo de un folio guardado sin desenlace, con la lista de folios desactualizada. */
@Composable
private fun AvisoDeSaldoSinConfirmar(texto: String) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Text(
            text = texto,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** TPV regla 19: los avisos en la PAX A910S (360×640), debajo de la banda del negocio y del aviso de D12. */
@Preview(showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun AvisosDeLaTiendaPreview() {
    AvoqadoTheme {
        Column(Modifier.fillMaxSize()) {
            VenueStatusBanner(status = VenueStatus.TRIAL)
            AvisoDeSaldoSinConfirmar(
                "Cobro con saldo sin confirmar en el folio W494E (\$20.00). No lo cobres otra vez: se comprueba en «Pedidos por pagar» " +
                    "cuando haya conexión.",
            )
            BandaDePagadosEnLinea(AvisoDePagados(TextosPorPagar.avisoDePagadosEnLinea(2), llevaAPorPagar = true)) {}
            BandaDePagadosEnLinea(AvisoDePagados(TextosPorPagar.abreTuTurno(1), llevaAPorPagar = false)) {}
            BandaDeComandaSinSalir(TextosPorPagar.comandasNoSalieron(listOf("WDY2C", "W6QYG", "WFEGW", "W7K3P", "W494E", "WAB12", "WCD34"))) {}
        }
    }
}

/**
 * AppNavigation
 *
 * Main navigation graph for Avoqado TPV.
 * Handles conditional routing based on:
 * 1. Terminal activation status
 * 2. User authentication status
 *
 * Flow:
 * Splash → (Not activated?) → Activation
 *       → (Activated + Not logged in?) → Login
 *       → (Logged in?) → Home
 *
 * Similar to Square POS navigation pattern.
 */
@Composable
fun AppNavigation(
    deviceInfoManager: DeviceInfoManager,
    secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
    sessionManager: SessionManager,
    isDarkMode: Boolean = false,
    onThemeToggle: () -> Unit = {},
    navController: NavHostController = rememberNavController(),
    startDestination: String = NavRoute.Splash.route
) {
    // 📺 Observe session expiring state for loading overlay
    val isSessionExpiring by sessionManager.isSessionExpiring.collectAsStateWithLifecycle()

    // 🌐 CONNECTION MONITORING (Square/Toast pattern)
    // Anchored to Activity lifecycle — survives navigation without recreation
    val activityOwner = LocalContext.current as ComponentActivity
    val connectionViewModel: com.jaac.avoqado_tpv.core.presentation.viewmodels.ConnectionViewModel = hiltViewModel(
        viewModelStoreOwner = activityOwner
    )
    val connectionState by connectionViewModel.state.collectAsStateWithLifecycle()

    // 🏥 DEVICE HEALTH MONITORING (Square/Toast/Shopify pattern)
    // Anchored to Activity lifecycle — survives navigation without recreation
    val deviceHealthViewModel: com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceHealthViewModel = hiltViewModel(
        viewModelStoreOwner = activityOwner
    )
    val deviceAlerts by deviceHealthViewModel.activeAlerts.collectAsStateWithLifecycle()
    val deviceAlertsExpanded by deviceHealthViewModel.isExpanded.collectAsStateWithLifecycle()

    // 📨 TPV MESSAGES (Dashboard → Terminal messaging)
    // Anchored to Activity lifecycle — survives navigation without recreation
    val tpvMessageViewModel: TpvMessageViewModel = hiltViewModel(
        viewModelStoreOwner = activityOwner
    )
    val tpvMessageState by tpvMessageViewModel.uiState.collectAsStateWithLifecycle()

    // 📚 TRAINING / LMS
    // Anchored to Activity lifecycle — survives navigation without recreation
    val trainingViewModel: com.jaac.avoqado_tpv.features.training.presentation.TrainingViewModel = hiltViewModel(
        viewModelStoreOwner = activityOwner
    )

    // 🔒 FORCE UPDATE CHECK
    // If there's a forced update, show blocking dialog
    val forceUpdateAlert = deviceAlerts.filterIsInstance<com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceAlert.UpdateAvailable>()
        .firstOrNull { it.isForced }

    // 🥝 KIOSK MODE OBSERVATION
    // When in kiosk mode, show simplified customer-facing navigation instead of staff UI
    val context = LocalContext.current
    val kioskEntryPoint = remember {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            AppNavigationEntryPoint::class.java
        )
    }
    val kioskModeManager = remember { kioskEntryPoint.kioskModeManager() }
    val isKioskMode by kioskModeManager.isKioskMode.collectAsStateWithLifecycle()
    val modulesRepository = remember { kioskEntryPoint.modulesRepository() }
    val apiDelArranque = remember { kioskEntryPoint.apiDelArranque() }
    val initializationManager = remember { kioskEntryPoint.initializationManager() }
    val isBlumonSdkInitialized by initializationManager.isInitialized.collectAsStateWithLifecycle()
    val cuentasDePago by remember { kioskEntryPoint.merchantRepository().getMerchants() }.collectAsStateWithLifecycle(initialValue = null)
    val connectionStateManager = remember { kioskEntryPoint.connectionStateManager() }
    val tpvSettingsRepository = remember { kioskEntryPoint.tpvSettingsRepository() }
    // 💵 D7 (19-nov-2026): «Pago rápido» sin red va en sólo efectivo y NO espera al lector de Blumon, con la MISMA regla
    // que un cobro de Cobrar sin orden (D2). Antes esperaba al lector (que sin red no termina de prepararse) y no dejaba
    // cobrar ni en efectivo tras abrir la app sin red. Con red, o con el lector ya listo, igual que antes: la tarjeta espera.
    val pagoRapidoVaEnSoloEfectivo: () -> Boolean = {
        cobrarSaltaElLector(
            hayLectorBlumon = BuildConfig.ENABLE_PAX_SDK,
            lectorListo = initializationManager.isInitialized.value,
            tarjetaSinRed = tarjetaSinRed(
                requiereServidorDeAvoqado = tpvSettingsRepository.getCurrentSettings().requireAvoqadoServerForCardPayment,
                esCobro = true,
                hayInternet = connectionStateManager.hasInternet(),
                conexionCompleta = connectionStateManager.isFullyConnected(),
            ),
        )
    }
    val remotePaymentCoordinator = remember { kioskEntryPoint.remotePaymentCoordinator() }
    val socketManager = remember { kioskEntryPoint.socketManager() }
    // 🧾 PEDIDOS POR PAGAR (tienda híbrida): el vigía vive con la actividad y, con sesión guardada, sondea solo
    // (también cuando SplashScreen restaura la sesión sin pasar por el login). Idempotente.
    val vigiaDeFolios = remember { kioskEntryPoint.vigiaDeFolios() }
    // 🎁 Tienda híbrida, parte 2: el cobro con saldo de un folio (lo mira el cobro remoto del POS antes de entrar).
    val cobroConSaldo = remember { kioskEntryPoint.cobroConSaldo() }
    // 🛒 D36: «atrás» antes de cobrar en «Cobrar» retira la venta que se creó en el SERVIDOR (si nunca se intentó cobrar).
    val retiroDeVentaSinCobro = remember { kioskEntryPoint.retiroDeVentaSinCobro() }
    LaunchedEffect(vigiaDeFolios) {
        vigiaDeFolios.iniciar(
            kotlinx.coroutines.CoroutineScope(activityOwner.lifecycleScope.coroutineContext + kotlinx.coroutines.Dispatchers.IO)
        )
    }
    val recordAngelPayRefundUseCase = remember { kioskEntryPoint.recordAngelPayRefundUseCase() }
    val paymentStateProvider = remember { kioskEntryPoint.paymentStateProvider() }
    // hz:b0c28cec:D20: el salto al PIN aplazado mientras la cajera ve el resultado de su cobro (marca de [SalidaAlPin.yaSalio]).
    // Codex r4 #4: `rememberSaveable` para que una actividad recreada (mismo proceso) no olvide que debe ir al PIN.
    var salidaAlPinPendiente by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Long?>(null) }
    // Codex r6 #1: el tope se guarda como hora límite (reloj desde el arranque), no se reinicia al recrear la actividad.
    var salidaAlPinVence by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0L) }
    // Por qué no se abre un cobro del POS: Avoqado retiró la terminal (hz:44e1b3e6:D1) o su sesión ya se cerró (D20).
    val motivoDeSalida: () -> String? = {
        when {
            secureStorage.estaRetirada() -> SalidaPorRetiro.MOTIVO
            salidaAlPinPendiente != null -> SalidaAlPin.MOTIVO_SIN_SESION
            else -> null
        }
    }
    val lockScreenManager = remember { kioskEntryPoint.lockScreenManager() }
    val maintenanceManager = remember { kioskEntryPoint.maintenanceManager() }
    val autorizacionDeGerente = remember { kioskEntryPoint.autorizacionDeGerente() }

    // Durable approved-but-unregistered attempts catch up after reconnect. Unique
    // WorkManager KEEP scheduling prevents repeated connection callbacks piling up.
    LaunchedEffect(socketManager) {
        socketManager.isConnected.distinctUntilChanged().collect { connected ->
            if (connected) {
                LedgerSweepScheduler.runOnceNow(context)
                // Checkpoint 2 · N3: al reconectar, consultar al servidor lo que quedó sin desenlace (sin retraso).
                LedgerSweepScheduler.runServerRecoveryNow(context)
            }
        }
    }

    // 📥 UPDATE REQUEST OBSERVATION (Remote update commands from dashboard)
    // When dashboard sends REQUEST_UPDATE command, show dialog to user
    val updateRequestManager = remember {
        if (!BuildConfig.ENABLE_PAX_SDK) {
            null
        } else {
            try {
                // Defensive init: prevents SDK DAL race on cold start.
                AppManager.init(context.applicationContext)
                kioskEntryPoint.updateRequestManager()
            } catch (e: Throwable) {
                Timber.w(e, "⚠️ [AppNavigation] UpdateRequestManager disabled: AppManager init failed")
                null
            }
        }
    }
    val updateRequestState = updateRequestManager
        ?.updateRequestState
        ?.collectAsStateWithLifecycle()
        ?.value
        ?: UpdateRequestState.Idle
    val updateCoroutineScope = rememberCoroutineScope()

    // 📡 REMOTE PAYMENTS (Socket.IO) - another POS asks this terminal to charge; start payment flow from any screen
    LaunchedEffect(remotePaymentCoordinator) {
        remotePaymentCoordinator.paymentRequests.collect { request ->
            val commandWindow = com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutionWindow
            commandWindow.beginAction()
            try {
            if (request.amountCents <= 0) {
                Timber.w("⚠️ [Remote] Ignoring non-positive amount: ${request.amountCents}")
                return@collect
            }

            val durableRequestId = request.socketRequestId ?: return@collect
            val admission = remotePaymentCoordinator.prepareSocketPaymentRequest(
                requestId = durableRequestId,
                awaitReady = { awaitPaxPaymentReady(context, initializationManager, "remote (socket) payment", tambienSinCuentas = true) },
                currentVenueId = { secureStorage.getVenueId() },
                // D669: bloqueada o en mantenimiento desde Avoqado, el cobro del POS no se reclama ni abre el lector.
                motivoDelCandado = {
                    // D20: con la sesión ya cerrada y la cajera viendo su resultado, nada nuevo: ni un cobro del POS encima.
                    motivoDeSalida() ?:
                    com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos.motivoDelCandado(
                        bloqueada = lockScreenManager.isCurrentlyLocked(),
                        enMantenimiento = maintenanceManager.isCurrentlyInMaintenance(),
                        sucursalSuspendida = secureStorage.sucursalSuspendida(),
                    )
                },
            )
            when (admission) {
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentAdmission.NOT_CLAIMABLE -> {
                    Timber.w("⚠️ [Remote] Request not claimable in active venue; no SDK launch (requestId=$durableRequestId)")
                    return@collect
                }
                is com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentAdmission.NotAdmitted -> {
                    // D8: no se abrió nada y nadie reclamó la solicitud: se contesta en el acto para que el POS no espere 5 min.
                    Timber.w("⚠️ [Remote] La Caja no admite el cobro: ${admission.motivo} (requestId=$durableRequestId)")
                    rejectRemotePaymentBeforeAuthorization(
                        socketManager = socketManager,
                        requestId = durableRequestId,
                        errorMessage = "En la terminal: ${admission.motivo}",
                    )
                    return@collect
                }
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentAdmission.NOT_READY,
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentAdmission.VENUE_CHANGED -> {
                    // This collector owns the claim and has not started any SDK.
                    rejectRemotePaymentBeforeAuthorization(
                        socketManager = socketManager,
                        requestId = durableRequestId,
                        errorMessage = if (admission == com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentAdmission.VENUE_CHANGED)
                            "La terminal cambió de sede antes de iniciar el cobro"
                        else com.jaac.avoqado_tpv.core.remotepayment.LECTOR_NO_LISTO_EN_LA_TERMINAL,
                    )
                    return@collect
                }
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentAdmission.READY -> Unit
            }
            // D20 (Codex r4 #2, r5 #2): la sesión pudo morir durante la admisión (espera a la base y al lector): no se abre
            // encima del resultado que la cajera está viendo. Ya reclamada y sin SDK: se contesta.
            // También si ya está en el PIN (sin sesión): no se abre un cobro encima. Sólo la PAX (A1).
            val motivoSinAbrir = motivoDeSalida()
            if (motivoSinAbrir != null || (com.jaac.avoqado_tpv.BuildConfig.ENABLE_PAX_SDK && !secureStorage.isAuthenticated())) {
                rejectRemotePaymentBeforeAuthorization(
                    socketManager = socketManager,
                    requestId = durableRequestId,
                    errorMessage = "En la terminal: ${motivoSinAbrir ?: SalidaAlPin.MOTIVO_SIN_SESION}",
                )
                return@collect
            }

            val currentRoute = navController.currentBackStackEntry?.destination?.route
            val onBlumonPayment = currentRoute == NavRoute.Payment.route
            val onAngelPayPayment = currentRoute == NavRoute.AngelPayPayment.route
            // Is the terminal GENUINELY busy (a live charge), vs merely SHOWING a resolved
            // result on the payment route? BOTH rails now publish `isChargeAttemptActive()` from
            // their own state stream, so neither uses the old route-only guard.
            //
            // The route-only guard conflated "a payment screen is open" with "busy": after ANY
            // resolved outcome the screen stays up (receipt/QR on success, message on decline), so
            // the terminal REJECTED every subsequent POS charge until a human tapped Home.
            // Reproduced on hardware 2026-07-14 — Nexgo (after a decline) and PAX (with the
            // receipt/QR of the previous sale on screen, terminal completely idle).
            //
            // Safe to share one flag across both rails: the route is picked by the COMPILE-TIME
            // constant BuildConfig.ENABLE_PAX_SDK (see isAppToAppPayment/getPaymentRoute), so a
            // PAX build never opens the AngelPay screen and a Nexgo build never opens the Blumon
            // one → exactly ONE writer per APK, never a race between the two VMs.
            //
            // The server's per-terminal arbitration already prevents a second socket charge from
            // arriving while one is truly in flight (incl. an E608-held retry, whose row stays
            // open), so a socket charge only reaches here when the slot is free.
            // 🔴 29-sep-2026: también una DEVOLUCIÓN que está hablando con AngelPay (unos segundos): navegar al cobro le
            // arrancaba la pantalla a media llamada. La marca caduca sola a los 2 min, así que nunca traba las ventas.
            // N1 (22-oct): las banderas se leen DENTRO de la regla, la misma que mira la bandeja antes de certificar el cese.
            val motivoParaNoIniciar = CobroRemotoDelPos.motivoParaNoIniciar(
                enPantallaDeCobro = onBlumonPayment || onAngelPayPayment,
                estado = paymentStateProvider,
            )
                // Parte 2 (Codex r2 #1): tampoco mientras cobra con saldo, ni sobre una cuenta con un saldo sin confirmar.
                ?: cobroConSaldo.motivoParaNoCobrarRemoto(request.orderId)
                // 6a2254: tampoco sobre la cuenta cuya pantalla muestra «Error registrando pago en efectivo» (PAX). Sólo esa cuenta.
                ?: CobroRemotoDelPos.motivoPorEfectivoSinRegistro(request.orderId, paymentStateProvider)
            if (motivoParaNoIniciar != null) {
                Timber.w("⚠️ [Remote] No se inicia el cobro (%s) - amount: ${request.amountCents}", motivoParaNoIniciar)
                // If this came via socket, send rejection back so iOS doesn't hang
                if (request.source == com.jaac.avoqado_tpv.core.remotepayment.PaymentSource.SOCKET) {
                    rejectRemotePaymentBeforeAuthorization(
                        socketManager = socketManager,
                        requestId = durableRequestId,
                        // H8: UNA sola verdad para «este aparato ya está cobrando», la misma que dice la barrera de la libreta.
                        errorMessage = motivoParaNoIniciar
                    )
                    Timber.i("📡 [Socket] Sent rejection for requestId=${request.socketRequestId}")
                }
                return@collect
            }
            // Stale result screen on EITHER rail (not busy — the guard above already let us
            // through): the payment screen reads its amount ONCE on entry and `launchSingleTop`
            // below would REUSE the existing entry without re-firing, so the new charge would
            // silently inherit the OLD screen (old amount, old socketRequestId). Pop back to Home
            // first and let the code below drive a clean screen. Mirrors the socket-cancel handler.
            if (onAngelPayPayment || onBlumonPayment) {
                Timber.i("🔄 [Socket] Stale result screen — returning to Home before the new charge")
                navController.previousBackStackEntry?.savedStateHandle?.let { clearPaymentArgs(it) }
                navController.navigate(NavRoute.Home.route) {
                    popUpTo(NavRoute.Home.route) { inclusive = false }
                    launchSingleTop = true
                }
            }

            val handle = navController.currentBackStackEntry?.savedStateHandle
            if (handle == null) {
                Timber.e("❌ [Remote] No backstack entry available - cannot start payment")
                rejectRemotePaymentBeforeAuthorization(
                    socketManager = socketManager,
                    requestId = durableRequestId,
                    errorMessage = "No se pudo abrir la pantalla de pago en la terminal",
                )
                return@collect
            }

            // Clear stale payment args to avoid contamination (order/refund/split)
            clearPaymentArgs(handle)

            val formattedAmount = formatAmountFromCents(request.amountCents)
            handle.set("initialAmount", formattedAmount)
            handle.set("skipReview", request.skipReview)
            handle.set("externalTipCents", request.tipCents)
            handle.set("externalRating", request.rating)
            handle.set("externalSkipReview", request.skipReview)

            // Dual-mode payment: Set orderId if present (triggers OrderPayment vs FastPayment)
            if (request.orderId != null) {
                handle.set("orderId", request.orderId)
                handle.set("skipLocalOrderValidation", true) // Order already validated by iOS
                Timber.i("📦 [Remote] ORDER PAYMENT mode | orderId=${request.orderId}")
            } else {
                Timber.i("💨 [Remote] QUICK PAYMENT mode (no orderId)")
            }

            // Pass payment source and socket request ID for result callback
            handle.set("paymentSource", request.source.name)
            handle.set("socketRequestId", request.socketRequestId)
            handle.set("socketProcessedByStaffId", request.processedByStaffId)

            val sourceLabel = request.source.name
            Timber.i("🔵 [$sourceLabel] Navigating to payment | amount=$formattedAmount | cents=${request.amountCents} | orderId=${request.orderId ?: "null"} | nexgo=${isAppToAppPayment()}")
            navController.navigate(getPaymentRoute()) {
                launchSingleTop = true
            }
            } finally { commandWindow.endAction() }
        }
    }

    // ↩️ DEVOLUCIÓN pedida desde el POS — abre el pago con sus opciones de reembolso.
    //
    // 🔴 Abrir la pantalla NO devuelve nada: el operador confirma en el aparato
    // (en Blumon hay que volver a pasar la tarjeta). Por eso se navega al detalle
    // del pago y NO se dispara la devolución sola.
    LaunchedEffect(remotePaymentCoordinator) {
        remotePaymentCoordinator.refundRequests.collect { request ->
            val commandWindow = com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutionWindow
            commandWindow.beginAction()
            try {
            // Nunca se le quita la pantalla a un cobro en curso: el cliente que
            // está pagando manda sobre una devolución que puede esperar. `isCharging` sólo cubre la llamada al banco: con «Acerca o inserta la
            // tarjeta» a la vista, el detalle se abría encima (hz:15ec4b14:D7). Es la misma regla que usa un cobro del POS.
            val enPantallaDeCobro = navController.currentDestination?.route.let { it == NavRoute.Payment.route || it == NavRoute.AngelPayPayment.route }
            if (paymentStateProvider.isCharging() || CobroRemotoDelPos.motivoParaNoIniciar(enPantallaDeCobro, paymentStateProvider) != null) {
                Timber.w("↩️ [Refund] Ignorada — hay un cobro en curso (paymentId=${request.paymentId})")
                socketManager.emitTerminalRefundResult(request.socketRequestId, "rejected", "La terminal está ocupada con un cobro o un reembolso. Espera a que termine e inténtalo otra vez.")
                return@collect
            }
            // D20 (Codex r6 #2): con la sesión cerrada y la cajera viendo su resultado, nada se abre encima (va al PIN al salir).
            if (salidaAlPinPendiente != null) {
                Timber.w("↩️ [Refund] Ignorada — la sesión se cerró y la cajera ve el resultado de su cobro (paymentId=${request.paymentId})")
                socketManager.emitTerminalRefundResult(request.socketRequestId, "rejected", SalidaAlPin.MOTIVO_SIN_SESION)
                return@collect
            }

            // D669 (Codex r1 #2): `HomeViewModel` ya la rechaza con candado, pero un LOCK que se estaba aplicando al llegar termina
            // antes de este punto (`beginAction` lo espera). Con candado no se abre nada.
            com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos.motivoDelCandado(
                bloqueada = lockScreenManager.isCurrentlyLocked(),
                enMantenimiento = maintenanceManager.isCurrentlyInMaintenance(),
                esDevolucion = true,
            )?.let { motivo ->
                Timber.w("↩️ [Refund] No se abre la devolución (paymentId=${request.paymentId}): $motivo")
                socketManager.emitTerminalRefundResult(request.socketRequestId, "rejected", motivo)
                return@collect
            }
            Timber.i("↩️ [Refund] Abriendo pago ${request.paymentId} para devolución")
            navController.abrirReembolsoDeLaCaja(
                NavRoute.Payments.createRoute(request.paymentId, request.socketRequestId, request.amountCents, request.tipRefundCents),
            )
            } finally { commandWindow.endAction() }
        }
    }

    // 🔐 GLOBAL SESSION EXPIRATION LISTENER
    // Observes session events from TokenAuthenticator and navigates accordingly
    // NOTE: Placed AFTER kiosk mode observation so we can exit kiosk mode if needed
    LaunchedEffect(salidaAlPinPendiente) {
        val marca = salidaAlPinPendiente ?: return@LaunchedEffect
        // Tope: un resultado que nunca llega (el SDK no regresa) o una cajera que se fue no dejan la terminal sin PIN.
        // Codex r7 #3: la espera de una corrutina se pausa si la PAX duerme; el reloj desde el arranque no. Se revisa cada 30 s.
        val reloj = kotlinx.coroutines.flow.flow {
            while (true) { emit(android.os.SystemClock.elapsedRealtime() >= salidaAlPinVence); kotlinx.coroutines.delay(SalidaAlPin.REVISION_MS) }
        }
        kotlinx.coroutines.flow.combine(paymentStateProvider.retencion, navController.currentBackStackEntryFlow, reloj) { retencion, entrada, vencio ->
            vencio || SalidaAlPin.yaSalio(entrada.destination.route, retencion, marca)
        }.first { it }
        Timber.w("🚪 [AppNavigation] D20: la cajera salió del resultado de su cobro - ahora sí, al PIN")
        salidaAlPinPendiente = null
        if (navController.currentBackStackEntry?.destination?.route != NavRoute.Login.route) {
            navController.navigate(NavRoute.Login.route) { popUpTo(0) { inclusive = true } }
        }
    }
    // hz:44e1b3e6:D1: ¿Avoqado la retiró (la marca que deja el latido) o ya se borró su activación? Desde cualquier pantalla, a «Activar
    // Terminal», cuando no hay nada en curso con el dinero.
    LaunchedEffect(Unit) {
        val commandExecutor = kioskEntryPoint.commandExecutor()
        var sinCobroDesde: Long? = null
        var suPantalla: String? = null
        while (true) {
            delay(SalidaPorRetiro.REVISION_MS)
            if (deviceInfoManager.isDeviceActivated()) {
                sinCobroDesde = null
                suPantalla = null
                continue
            }
            val dineroEnCurso = commandExecutor.dineroEnCurso() || cobroConSaldo.motivoParaNoCobrarRemoto(null) != null ||
                kioskEntryPoint.tableSession().efectivoSinGuardar.get() > 0
            val cobroEnCurso = dineroEnCurso || commandExecutor.cobroEnCurso()
            val ahora = android.os.SystemClock.elapsedRealtime()
            sinCobroDesde = if (cobroEnCurso) null else sinCobroDesde ?: ahora
            val pantalla = navController.currentBackStackEntry
            if (suPantalla == null || dineroEnCurso) suPantalla = pantalla?.id
            if (SalidaPorRetiro.toca(
                    ruta = pantalla?.destination?.route,
                    kiosco = kioskModeManager.isKioskMode.value,
                    suPantalla = pantalla?.id == suPantalla,
                    cobroEnCurso = cobroEnCurso,
                    dineroEnCurso = dineroEnCurso,
                    sinCobroMs = ahora - (sinCobroDesde ?: ahora),
                )
            ) {
                sessionManager.notifyTerminalDeactivated()
            }
        }
    }
    LaunchedEffect(Unit) {
        sessionManager.sessionEvents.collect { event ->
            when (event) {
                is SessionEvent.Expired -> {
                    // 🥝 If in kiosk mode, exit it first before navigating
                    // The navController in kiosk mode uses KioskNavigation's NavHost
                    // which doesn't have Login route, causing crash
                    if (kioskModeManager.isKioskMode.value) {
                        Timber.w("🚪 [AppNavigation] Session expired in kiosk mode - exiting kiosk first")
                        kioskModeManager.exitKioskMode()
                        // After exiting kiosk mode, the staff NavHost will render
                        // and SplashScreen will navigate to Login (user not authenticated)
                    } else {
                        // ✅ Guard: Don't navigate if already on Login screen
                        // This prevents race condition where LoginViewModel is recreated
                        // and loses VenueNotOperational state (e.g., venue suspended error)
                        val currentRoute = navController.currentBackStackEntry?.destination?.route
                        val retencion = paymentStateProvider.retencion.value
                        if (salidaAlPinPendiente != null) {
                            Timber.d("🔐 [AppNavigation] D20: otro Expired con la salida al PIN ya aplazada - se ignora")
                        } else if (SalidaAlPin.aplazar(currentRoute, kiosco = false, retencion = retencion)) {
                            // hz:b0c28cec:D20: la tarjeta ya está en el banco o su resultado a la vista: la cajera lo ve y sale ella.
                            Timber.w("🚪 [AppNavigation] D20: sesión expirada con un cobro en pantalla - el PIN espera a que salga")
                            salidaAlPinVence = android.os.SystemClock.elapsedRealtime() + SalidaAlPin.TOPE_MS
                            salidaAlPinPendiente = retencion.vecesSoltada
                        } else if (SalidaAlPin.saltaAhora(currentRoute)) {
                            Timber.w("🚪 [AppNavigation] Session expired - navigating to Login")
                            navController.navigate(NavRoute.Login.route) {
                                popUpTo(0) { inclusive = true } // Clear entire back stack
                            }
                        } else {
                            Timber.d("🔐 [AppNavigation] Already on Login or Activation screen - ignoring SessionEvent.Expired")
                        }
                    }
                    // Reset the expiring state after navigation completes
                    sessionManager.resetSessionExpiringState()
                    // Nadie debe quedarse esperando el PIN de un gerente de la sesión que murió.
                    autorizacionDeGerente.cancelarTodo()
                }
                is SessionEvent.TerminalDeactivated -> {
                    salidaAlPinPendiente = null // D20: ya esperó al cobro y a su resultado en [SalidaPorRetiro]

                    // 🥝 If in kiosk mode, exit it first before navigating
                    // The navController in kiosk mode uses KioskNavigation's NavHost
                    // which doesn't have Activation route, causing crash
                    if (kioskModeManager.isKioskMode.value) {
                        Timber.e("🔐 [AppNavigation] Terminal deactivated in kiosk mode - exiting kiosk first")
                        kioskModeManager.exitKioskMode()
                        // After exiting kiosk mode, the staff NavHost will render
                        // and SplashScreen will navigate to Activation (terminal not activated)
                    } else {
                        Timber.e("🔐 [AppNavigation] Terminal deactivated - navigating to Activation")
                        navController.navigate(NavRoute.Activation.route) {
                            popUpTo(0) { inclusive = true } // Clear entire back stack
                        }
                    }
                    // Reset the expiring state after navigation completes
                    sessionManager.resetSessionExpiringState()
                }

                is SessionEvent.TokenRefreshed -> {
                    // Handled by HomeViewModel - socket reconnection with fresh token
                    Timber.d("🔄 [AppNavigation] Token refreshed (socket reconnect handled by HomeViewModel)")
                }
            }
        }
    }

    // 🥝 KIOSK PAYMENT STATE
    // Track when we're in the middle of a kiosk payment to show staff PaymentScreen
    var kioskPaymentOrderId by remember { mutableStateOf<String?>(null) }
    var kioskPaymentAmount by remember { mutableStateOf<Long?>(null) }
    var kioskPaymentOrderNumber by remember { mutableStateOf<String?>(null) }
    var kioskPaymentStaffId by remember { mutableStateOf<String?>(null) }  // 🥝 Staff ID for sales attribution
    val isKioskPaymentInProgress = kioskPaymentOrderId != null

    // 🥝 KIOSK SUCCESS STATE
    // Track when to show success screen after kiosk payment
    var kioskSuccessOrderNumber by remember { mutableStateOf<String?>(null) }
    var kioskSuccessReceipt by remember { mutableStateOf<com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt?>(null) }
    var kioskSuccessOrderItems by remember { mutableStateOf<List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>?>(null) }
    val isKioskSuccessInProgress = kioskSuccessOrderNumber != null

    // 🥝 KIOSK CART CLEARING
    // Store clearCart function from KioskNavigation to clear cart after payment success
    var kioskClearCart by remember { mutableStateOf<(() -> Unit)?>(null) }

    // 🥝 KIOSK SUCCESS SCREEN - Render directly when payment completed
    DisposableEffect(navController, isKioskMode) {
        val window = com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutionWindow
        val listener = androidx.navigation.NavController.OnDestinationChangedListener { _, destination, _ ->
            window.setRoute(if (isKioskMode) null else destination.route)
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener); window.setRoute(null) }
    }
    // Cualquier cambio REAL de destino (cobro remoto, sesión vencida) cierra la espera del PIN.
    // Se registra una sola vez: Android emite el destino actual al registrar, y esa primera emisión no cancela.
    DisposableEffect(navController) {
        var visto: String? = null
        var yaVio = false
        val listener = androidx.navigation.NavController.OnDestinationChangedListener { _, destination, _ ->
            val ruta = destination.route
            if (yaVio && ruta != visto) autorizacionDeGerente.cancelarTodo()
            visto = ruta
            yaVio = true
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    // Diálogo del PIN de gerente: una sola vez, en la raíz y antes de los `return` del kiosco.
    val promptDePin by autorizacionDeGerente.prompt.collectAsStateWithLifecycle()
    promptDePin?.let { p ->
        com.jaac.avoqado_tpv.features.permissions.presentation.override.PinDeGerenteDialog(
            prompt = p,
            onEnviar = { autorizacionDeGerente.enviarPin(p.id, it) },
            onCancelar = { autorizacionDeGerente.cancelar(p.id) },
        )
    }
    val applyingCommand by com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutionWindow.executing.collectAsStateWithLifecycle()
    if (applyingCommand) {
        androidx.compose.ui.window.Dialog(onDismissRequest = {}, properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
            AvoqadoLoadingOverlay(message = "Aplicando comando de la terminal…")
        }
    }
    // This bypasses the staff NavHost to avoid navigation race conditions
    if (isKioskMode && isKioskSuccessInProgress) {
        // 🖨️ Get printer and API service from EntryPoint for receipt printing/email
        val printerManager = remember { kioskEntryPoint.printerManager() }
        val paymentApiService = remember { kioskEntryPoint.paymentApiService() }
        val coroutineScopeForKiosk = rememberCoroutineScope()

        com.jaac.avoqado_tpv.features.kiosk.presentation.screens.KioskSuccessScreen(
            orderNumber = kioskSuccessOrderNumber!!,
            receipt = kioskSuccessReceipt,
            orderItems = kioskSuccessOrderItems,
            onTimeout = {
                Timber.i("🥝 [KIOSK] Success timeout - clearing cart and navigating to menu for new order")
                // Clear cart after successful payment
                kioskClearCart?.invoke()
                kioskSuccessOrderNumber = null
                kioskSuccessReceipt = null
                kioskSuccessOrderItems = null
                // 🥝 Navigate to Menu for new order (not Cart which was the previous destination)
                // Using kioskModeManager to set order in progress, then navigate
                kioskModeManager.setOrderInProgress(true)
                navController.navigate(NavRoute.KioskMenu.route) {
                    // Clear entire backstack and start fresh with Menu
                    popUpTo(0) { inclusive = true }
                }
            },
            onPrintReceipt = {
                // 🖨️ Print receipt using simplified kiosk receipt format
                kioskSuccessReceipt?.let { receipt ->
                    coroutineScopeForKiosk.launch {
                        Timber.i("🥝 [KIOSK] Printing receipt for order: $kioskSuccessOrderNumber")
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            val fiscal = secureStorage.datosFiscalesDelTicket(secureStorage.getVenueId())
                            printerManager.printKioskReceipt(
                                orderNumber = kioskSuccessOrderNumber ?: "",
                                receiptUrl = receipt.receiptUrl,
                                amount = receipt.amount.toString(),
                                tipAmount = receipt.tipAmount.toString(),
                                venueName = secureStorage.getVenueName(),
                                venueLogoUrl = secureStorage.getVenueLogo(),
                                venueLegalName = fiscal.legalName,
                                venueRfc = fiscal.rfc,
                                venueRegimenFiscal = fiscal.regimenFiscal, // hz:41d22374:D3
                                venueAddress = secureStorage.getVenueAddress(),
                                venueCity = secureStorage.getVenueCity(),
                                venueState = secureStorage.getVenueState(),
                                venueZipCode = secureStorage.getVenueZipCode(),
                                autofacturaAvailable = receipt.autofacturaAvailable
                            )
                        }
                    }
                } ?: Timber.w("🥝 [KIOSK] Cannot print - no receipt available")
            },
            onSendReceipt = { email ->
                // 📧 Send receipt by email
                kioskSuccessReceipt?.let { receipt ->
                    coroutineScopeForKiosk.launch {
                        Timber.i("🥝 [KIOSK] Sending receipt to: $email")
                        try {
                            val venueId = secureStorage.getVenueId()
                            if (venueId != null) {
                                val request = com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptRequest(
                                    recipientEmail = email
                                )
                                val response = paymentApiService.sendReceipt(
                                    venueId = venueId,
                                    paymentId = receipt.paymentId,
                                    request = request
                                )
                                if (response.isSuccessful && response.body()?.success == true) {
                                    Timber.i("✅ [KIOSK] Receipt sent successfully to: $email")
                                } else {
                                    Timber.e("❌ [KIOSK] Failed to send receipt: ${response.errorBody()?.string()}")
                                }
                            } else {
                                Timber.e("❌ [KIOSK] Cannot send receipt - no venueId")
                            }
                        } catch (e: Exception) {
                            Timber.e(e, "❌ [KIOSK] Error sending receipt")
                        }
                    }
                } ?: Timber.w("🥝 [KIOSK] Cannot send receipt - no receipt available")
            }
        )
        return // Don't show anything else during kiosk success
    }

    // 🥝 KIOSK PAYMENT SCREEN - Render PaymentScreen directly
    // This bypasses the staff NavHost to avoid race with SplashScreen
    if (isKioskMode && isKioskPaymentInProgress) {
        if (BuildConfig.ENABLE_PAX_SDK && !isBlumonSdkInitialized) {
            LaunchedEffect(kioskPaymentOrderId) {
                val ready = awaitPaxPaymentReady(context, initializationManager, "Kiosk payment", tambienSinCuentas = true)
                if (!ready) {
                    kioskPaymentOrderId = null
                    kioskPaymentAmount = null
                    kioskPaymentOrderNumber = null
                    kioskPaymentStaffId = null
                }
            }
            AvoqadoLoadingOverlay(message = "Preparando sistema de pagos...", modifier = Modifier.consumirToques())
            return
        }

        // Amount is already in pesos (DB stores pesos)
        val amountPesos = remember(kioskPaymentAmount) {
            java.math.BigDecimal(kioskPaymentAmount!!)
        }

        PaymentScreen(
            initialAmount = amountPesos.toString(),
            orderId = kioskPaymentOrderId,
            orderNumber = kioskPaymentOrderNumber,
            tableId = null,  // Kiosk orders don't have tables
            skipReview = false,  // Show rating/tip if enabled
            // Split payment params (not applicable for kiosk)
            splitType = null,
            equalPartsPartySize = null,
            equalPartsPayedFor = null,
            paidProductIds = emptyList(),
            // Refund params (not applicable for kiosk)
            isRefundMode = false,
            refundAmount = null,
            refundReason = null,
            originalPaymentId = null,
            originalOrderId = null,
            originalTotalAmount = null,
            originalTipAmount = null,
            refundMerchantAccountId = null,
            refundBlumonSerialNumber = null,
            originalOperationNumber = null,
            refundVenueId = null,
            // Pay-later context (not applicable for kiosk)
            wasPayLaterOrder = false,
            payLaterOrdersCount = 0,
            // 🥝 KIOSK MODE PARAMS
            isKioskPayment = true,
            kioskStaffId = kioskPaymentStaffId,  // 🥝 Staff ID for sales attribution (commissions/tips)
            onKioskPaymentSuccess = { displayOrderNumber, receipt, orderItems ->
                // Clear kiosk payment state and show success screen with receipt
                Timber.i("🥝 [KIOSK] Payment success - showing success screen with order: $displayOrderNumber, receipt: ${receipt != null}, items: ${orderItems?.size}")
                kioskPaymentOrderId = null
                kioskPaymentAmount = null
                kioskPaymentOrderNumber = null
                kioskPaymentStaffId = null
                kioskSuccessOrderNumber = displayOrderNumber
                kioskSuccessReceipt = receipt
                kioskSuccessOrderItems = orderItems
            },
            onNavigateBack = {
                // Cancel payment - return to kiosk navigation (cart)
                Timber.i("🥝 [KIOSK] Payment cancelled - returning to kiosk")
                kioskPaymentOrderId = null
                kioskPaymentAmount = null
                kioskPaymentOrderNumber = null
                kioskPaymentStaffId = null
                // Will automatically show KioskNavigation (kiosk mode still active)
            },
            onNavigateHome = {
                // Not used in kiosk success (kiosk has its own success screen)
            },
            onNavigateToShifts = {
                // 🥝 In kiosk mode, we can't navigate to shifts (route doesn't exist in kiosk NavHost)
                // Instead, exit kiosk mode - staff will need to open shift from normal UI
                Timber.w("🥝 [KIOSK] Shift required but not available in kiosk mode - exiting kiosk")
                Timber.w("🥝 [KIOSK] → Staff should open shift from normal UI, then re-enable kiosk mode")
                kioskModeManager.exitKioskMode()
                kioskPaymentOrderId = null
                kioskPaymentAmount = null
                kioskPaymentOrderNumber = null
                kioskPaymentStaffId = null
                // After exiting kiosk mode, staff NavHost will render at Splash
                // which will navigate to Home (if authenticated) where they can open shift
            },
            // These callbacks are not applicable for kiosk mode
            onNavigateToNewOrder = { /* Not used in kiosk */ },
            onNavigateToSerializedSale = { /* Not used in kiosk */ },
            onNavigateToNewFastPayment = { /* Not used in kiosk */ },
            onClearTableAndReturnToFloorPlan = { /* Not used in kiosk */ },
            onNavigateToOrder = { _, _ -> /* Not used in kiosk */ },
            onNavigateToPayLaterOrders = { /* Not used in kiosk */ }
        )
        return // Don't show anything else during kiosk payment
    }

    // 🔒 FORCE UPDATE DIALOG (Global - Shows in ALL modes including kiosk)
    // When backend flags update as FORCE, block app usage until updated
    // Rendered AFTER navigation content so navController has routes available
    // But Dialog overlays on top, so it still blocks interaction

    // 🥝 KIOSK MODE - Separate navigation graph for self-service
    if (isKioskMode) {
        com.jaac.avoqado_tpv.features.kiosk.presentation.KioskNavigation(
            navController = navController,
            onExitKiosk = {
                // Just exit kiosk mode - the recomposition will render the main NavHost
                // No need to navigate since the kiosk graph doesn't have "home" route
                kioskModeManager.exitKioskMode()
            },
            onNavigateToPayment = { orderId, amount, orderNumber, staffId ->
                // Set kiosk payment state to trigger PaymentScreen render
                kioskPaymentOrderId = orderId
                kioskPaymentAmount = amount
                kioskPaymentOrderNumber = orderNumber
                kioskPaymentStaffId = staffId  // 🥝 Staff ID for sales attribution
                Timber.i("🥝 [KIOSK] Starting payment: orderId=$orderId, amount=$amount, orderNumber=$orderNumber, staffId=$staffId")
            },
            onClearCartRequest = { clearCartFn ->
                // Store the clearCart function from KioskNavigation's ViewModel
                // Called after payment success to clear cart items
                kioskClearCart = clearCartFn
                Timber.d("🥝 [KIOSK] Cart clear function registered from KioskNavigation")
            }
        )
        return // Don't show staff navigation when in kiosk mode
    }

    Column(modifier = Modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.surface)
        // La app va sin barra del sistema. Si se asoma un momento (al abrir una ventana), pasa encima: haciéndole lugar, toda la pantalla
        // brincaba 24 dp y de regreso (hz:9a3fa1e1:D4). Se consume aquí para que nadie de abajo se lo haga tampoco.
        .consumeWindowInsets(WindowInsets.statusBars)
    ) {
        // 🏥 UNIFIED ALERT SYSTEM (Square/Toast pattern)
        // Shows ALL alerts in priority order: connection (P0, P2) + device health (P1, P3-P6)
        // Single expandable banner instead of separate ConnectionBanner + DeviceAlertBanner
        // ConnectionViewModel still handles reconnection logic, but alerts show here
        // Don't show banner if there's a FORCE update (modal handles it)
        val alertsToShow = if (forceUpdateAlert != null) {
            deviceAlerts.filterNot { it is com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceAlert.UpdateAvailable }
        } else {
            deviceAlerts
        }

        val connectionRetry by deviceHealthViewModel.connectionRetry.collectAsStateWithLifecycle()

        com.jaac.avoqado_tpv.core.presentation.components.DeviceAlertBanner(
            alerts = alertsToShow,
            retryState = connectionRetry,
            loCobrado = deviceHealthViewModel.loCobrado.collectAsStateWithLifecycle().value,
            isExpanded = deviceAlertsExpanded,
            onToggleExpand = { deviceHealthViewModel.toggleExpanded() },
            onDismiss = { alert -> deviceHealthViewModel.dismissAlert(alert) },
            onRetry = { tappedAlert ->
                // 🔴 Cada botón hace SOLO lo que su banner promete.
                //
                // Antes los dos caminos corrían siempre: tocar "Reintentar" en el banner de
                // CONEXIÓN también llamaba a retryFailedPayments(), que resetea pagos
                // FAILED→PENDING incluidos los PERMANENTES. O sea que un botón que dice
                // "reintentar conexión" manoseaba la cola de dinero sin que nadie lo pidiera,
                // y encima soltaba un toast de pagos que el cajero no había pedido.
                //
                // Un intento previo gateó el TOAST pero no la ACCIÓN, así que el efecto sobre
                // la cola seguía ahí, sólo que ya sin aviso — peor, no mejor.
                val isPaymentAlert = tappedAlert is
                    com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceAlert.PendingPayments

                if (isPaymentAlert) {
                    // Reset FAILED→PENDING (incl. permanent). onResult SIEMPRE dispara, aun
                    // con 0: sin eso, un toque que no encontró nada dejaba al operador sin
                    // ninguna señal de que algo pasó.
                    val alertaDeCola = tappedAlert as
                        com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceAlert.PendingPayments
                    deviceHealthViewModel.retryFailedPayments { resetCount ->
                        // El texto sabe de devoluciones: «1 devolución rechazada» en el banner ya no
                        // contesta «No hay pagos pendientes» (ver PendingPayments.mensajeTrasReintentar).
                        Toast.makeText(context, alertaDeCola.mensajeTrasReintentar(resetCount), Toast.LENGTH_SHORT).show()
                        // No esperar los 15 min del worker. Aquí, ya con las citas adelantadas en la base (hz:ee73fffa:D1, Codex r1 #1).
                        PaymentSyncScheduler.runNow(context)
                    }
                } else {
                    // Banner de conexión: reintenta la CONEXIÓN y nada más. La cola de pagos
                    // no se toca — el worker la drena solo cuando la red vuelve.
                    connectionViewModel.forceCheck()
                    // El desenlace se ve EN EL BANNER (spinner en el boton, y "No se pudo
                    // conectar" si se agota la ventana), no en un Toast abajo que anunciaba
                    // el intento y nunca contaba como termino.
                    deviceHealthViewModel.markConnectionRetryStarted()
                }
            },
            onUpdate = {
                if (BuildConfig.ENABLE_PAX_SDK) {
                    navController.navigate(NavRoute.SelfUpdate.route)
                } else {
                    Timber.w("🧪 Self-update disabled for this flavor")
                }
            } // For update alerts
        )

        // Persisted uncertain/approved-but-unregistered attempts remain visible after
        // restart. A venue key resets collection immediately when activation changes.
        val bannerRoute = navController.currentBackStackEntryAsState().value?.destination?.route
        val bannerVenueId = secureStorage.getVenueId()
        // 🔴 Las TRES pantallas donde el aviso cambia una decisión, no sólo el Inicio.
        // Desde F0 una obligación pendiente cerca su VENTA y ya no apaga la terminal, así que se
        // puede volver a cobrar entrando por otra puerta: el carrito (que crea una orden NUEVA,
        // con otra identidad) o el Pago rápido (que no lleva orden). Ésas son exactamente las dos
        // rutas que la auditoría de Codex señaló, y el aviso tiene que estar AHÍ — en el Inicio
        // llega tarde. Ver [AvisoDeCobrosPendientes].
        val rutasQueCobran = NavRoute.RUTAS_QUE_AVISAN_DE_COBROS_PENDIENTES
        if (bannerRoute in rutasQueCobran && !bannerVenueId.isNullOrBlank()) {
            key(bannerVenueId) {
                val pendingFlow = remember(bannerVenueId) {
                    remotePaymentCoordinator.observePendingObligations(bannerVenueId)
                }
                val pendientes by pendingFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                // 🔴 Decisión del founder (23-sep, «corrige y avisa»): el cobro que la terminal dio por NO cobrado y Avoqado SÍ
                // registró. Hasta hoy apartaba el aparato para siempre (Codex r17/r18, P1); ahora sale aquí, con «Entendido».
                val libretaDelAviso = remember { kioskEntryPoint.paymentAttemptLedger() }
                val porConfirmarFlow = remember(bannerVenueId) { libretaDelAviso.observarCobrosPorReconocer(bannerVenueId) }
                val porConfirmar by porConfirmarFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                val alcanceDelAviso = rememberCoroutineScope()
                // La antigüedad se recalcula sola: un «hace 1 min» congelado media hora miente.
                var ahora by remember { mutableStateOf(System.currentTimeMillis()) }
                val hayQueAvisar = pendientes.isNotEmpty() || porConfirmar.isNotEmpty()
                LaunchedEffect(hayQueAvisar) {
                    while (hayQueAvisar) {
                        ahora = System.currentTimeMillis()
                        delay(30_000)
                    }
                }
                porConfirmar.firstOrNull()?.let { cobro ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = AvisoDeCobrosPendientes.cobroQueSiPaso(cobro.amountCents + cobro.tipCents, cobro.createdAt, ahora),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                // Quién lo confirmó: el nombre y el id del que tiene la sesión (queda en la fila).
                                val quien = listOfNotNull(secureStorage.getStaffName(), secureStorage.getStaffId()?.let { "($it)" })
                                    .joinToString(" ").ifBlank { "sin sesión" }
                                alcanceDelAviso.launch { libretaDelAviso.reconocerCobroRegistrado(bannerVenueId, cobro.attemptId, quien) }
                            }) {
                                Text("Entendido")
                            }
                        }
                    }
                }
                val aviso = AvisoDeCobrosPendientes.texto(pendientes, ahora)
                // D22: montado siempre (sin aviso no pinta nada), para que el resultado de declarar el último cobro se alcance a leer.
                run {
                    // 🔴 El aviso se TOCA y lleva al historial de pagos (founder, 21-sep). Antes sólo ofrecía «Ayuda»: le decía al
                    // cajero que hay un cobro sin confirmar y lo dejaba sin ningún sitio donde comprobar si entró. Sigue sin poder
                    // taparse: se resuelve declarando («No se cobró», founder, 3-nov) o cuando la obligación se resuelve, nunca
                    // porque alguien lo esconda. Además se quita solo a los 10 min, en toda terminal (founder: 24-sep la PAX, 25-sep todas).
                    com.jaac.avoqado_tpv.features.payment.presentation.BannerDeCobrosPendientes(
                        aviso = aviso,
                        venueId = bannerVenueId,
                        ahora = ahora,
                        declaracion = remember { kioskEntryPoint.declaracionDesdeElAviso() },
                        onRevisar = { navController.navigate(NavRoute.Payments.createRoute()) },
                        onAyuda = { navController.navigate(NavRoute.Support.route) },
                    )
                }
                // D12: un cobro con saldo de un folio guardado sin desenlace, cuando la lista de folios no está al día (la app arrancó
                // sin red, se cayó la red o un 4xx). Sin esto no había recuadro ni marca y la cajera podía cobrar el folio otra vez como
                // venta normal. Sólo lee lo guardado en el aparato; se relee al cambiar de pantalla (Inicio ↔ Cobrar ↔ Pago rápido).
                // D12 r3: el lector nunca lanza; null = el almacén cifrado no se deja leer, y el aviso lo dice (nunca pasa por «no hay»).
                val estadoDeLosFolios by vigiaDeFolios.estado.collectAsStateWithLifecycle()
                val saldosGuardados by androidx.compose.runtime.produceState<List<com.jaac.avoqado_tpv.features.giftcards.data.SolicitudDeSaldo>?>(
                    emptyList(), bannerRoute,
                ) {
                    value = withContext(Dispatchers.IO) { cobroConSaldo.pendientes() }
                }
                avisoDeSaldoSinConfirmar(estadoDeLosFolios, saldosGuardados)?.let { AvisoDeSaldoSinConfirmar(it) }
            }
        }

        // 🔔 D661 (Ruling 19 · 68 · 69): mientras suena un pedido pagado en línea, lo dice arriba toda pantalla donde la cajera puede usar
        // la terminal (no con una venta en curso en el cobro con tarjeta, ni en el kiosco o antes de la sesión) y lleva a «Pedidos por
        // pagar»; y las comandas que no salieron, también. Ruling 68: el vigía sólo se anuncia como «puedo avisar»
        // con el aviso a la vista; para eso sabe qué pantalla hay enfrente.
        LaunchedEffect(bannerRoute) { vigiaDeFolios.rutaALaVista = bannerRoute }
        AvisosDeLaTienda(
            estado = vigiaDeFolios.estado,
            ruta = bannerRoute,
            cobro = paymentStateProvider,
            bloqueo = lockScreenManager.isLocked,
            mantenimiento = maintenanceManager.isInMaintenance,
            // Ronda 4: desde el cobro con tarjeta sale primero al Inicio, como toda salida del cobro; la venta en curso se lee al tocar.
            onVer = {
                navController.verPedidosPorPagar(
                    ventaEnCurso = paymentStateProvider.isChargeAttemptActive() || paymentStateProvider.isCharging(),
                )
            },
            onEntendido = vigiaDeFolios::descartarComandasSinSalir,
        )

        // Main navigation content (takes remaining space)
        Box(modifier = Modifier.weight(1f)) {
            NavHost(
                navController = navController,
                startDestination = startDestination
            ) {
        // Splash Screen - Determines initial route based on activation status
        // Also fetches venue modules at startup so features are available from the beginning
        composable(NavRoute.Splash.route) {
            SplashScreen(
                deviceInfoManager = deviceInfoManager,
                secureStorage = secureStorage,
                modulesRepository = modulesRepository,
                apiDelArranque = apiDelArranque,
                onNavigateToActivation = {
                    navController.navigate(NavRoute.Activation.route) {
                        popUpTo(NavRoute.Splash.route) { inclusive = true }
                    }
                },
                onNavigateToLogin = {
                    navController.navigate(NavRoute.Login.route) {
                        popUpTo(NavRoute.Splash.route) { inclusive = true }
                    }
                },
                onNavigateToHome = {
                    navController.navigate(NavRoute.Home.route) {
                        popUpTo(NavRoute.Splash.route) { inclusive = true }
                    }
                }
            )
        }

        // Activation Screen - Enter 6-char activation code or scan QR
        composable(NavRoute.Activation.route) {
            val viewModel: ActivationViewModel = hiltViewModel()
            val state by viewModel.state.collectAsStateWithLifecycle()
            val avisoDeRetirada by viewModel.avisoDeRetirada.collectAsStateWithLifecycle()

            // 📱 QR Scanner state
            var showQrScanner by remember { mutableStateOf(false) }

            // Navigate to Login after successful activation or auto-detected activation
            LaunchedEffect(state) {
                when (state) {
                    is ActivationState.Success,
                    is ActivationState.AlreadyActivated -> if (viewModel.hayQueReabrir) {
                        com.jaac.avoqado_tpv.features.cobropropio.reiniciarLaApp(context)
                    } else {
                        navController.navigate(NavRoute.Login.route) {
                            popUpTo(NavRoute.Activation.route) { inclusive = true }
                        }
                    }
                    else -> { /* Stay on activation screen */ }
                }
            }

            // Auto-retry: Check if terminal is already activated on backend every 10 seconds
            // This handles the case where user arrives here because server was down,
            // but the terminal IS activated. When server comes back, auto-navigate to Login.
            LaunchedEffect(Unit) {
                while (true) {
                    val isActivated = viewModel.checkAlreadyActivatedOnBackend()
                    if (isActivated) {
                        Timber.i("🔄 [Activation] Auto-retry detected activation - stopping loop")
                        break // Terminal activated, navigation will happen via state change
                    }
                    delay(10_000) // 10 seconds
                }
            }

            // 📱 Show dedicated QR Scanner for activation
            if (showQrScanner) {
                com.jaac.avoqado_tpv.features.activation.presentation.components.ActivationQrScannerScreen(
                    onQrScanned = { qrData ->
                        Timber.d("📱 [Activation] QR scanned: $qrData")
                        // Parse QR data and extract activation code
                        viewModel.processQrActivation(qrData)
                        showQrScanner = false
                    },
                    onClose = {
                        showQrScanner = false
                    }
                )
            } else {
                // Render UI
                ActivationScreen(
                    serialNumber = viewModel.serialNumber,
                    onActivate = viewModel::activate,
                    isLoading = state is ActivationState.Loading,
                    errorMessage = (state as? ActivationState.Error)?.message,
                    configErrorMessage = (state as? ActivationState.ConfigError)?.message,
                    onRetryConfig = if (state is ActivationState.ConfigError) viewModel::retryConfigFetch else null,
                    onOpenQrScanner = { showQrScanner = true },
                    avisoDeRetirada = avisoDeRetirada,
                    otraSucursal = state is ActivationState.OtraSucursal,
                    onActivarDeTodasFormas = viewModel::activarDeTodasFormas,
                    onAhoraNo = viewModel::resetState
                )
            }
        }

        // Login Screen - PIN authentication
        composable(NavRoute.Login.route) {
            val context = LocalContext.current
            // Get venueId from DeviceInfoManager (saved during activation)
            val venueId = deviceInfoManager.getVenueId() ?: ""

            LoginScreen(
                venueId = venueId,
                onLoginSuccess = {
                    // Start heartbeat after successful login
                    Timber.d("🔑 Login successful - Starting heartbeat")
                    HeartbeatScheduler.start(context)

                    // Start payment sync worker (offline payment queue)
                    Timber.d("💾 Login successful - Starting payment sync")
                    PaymentSyncScheduler.start(context)

                    // 📒 Libreta shadow sweep (periodic 6h + one-shot catch-up; self-gated by paymentLedgerMode)
                    LedgerSweepScheduler.schedule(context)
                    LedgerSweepScheduler.runOnceNow(context)

                    // 📍 Cambaceo: hourly promoter location ping (self-gated by venue flag + 11-18h window)
                    PromoterLocationScheduler.start(context)

                    // hz:784afc7f:D1: la banda de pagados en línea habla de la asistencia de quien ACABA de entrar, no de quien estaba.
                    vigiaDeFolios.entroAlguien()

                    // Lo que necesita Inicio (permisos, funciones, configuración…) ya se esperó en AuthRepository.loginWithPin.
                    navController.navigate(NavRoute.Home.route) {
                        popUpTo(NavRoute.Login.route) { inclusive = true }
                    }
                },
                onNavigateToActivation = {
                    // Navigate to activation when terminal is not activated
                    Timber.d("🔐 Terminal not activated - Navigating to activation screen")
                    navController.navigate(NavRoute.Activation.route) {
                        popUpTo(NavRoute.Login.route) { inclusive = true }
                    }
                }
            )
        }

        // Home Screen - Main dashboard
        composable(NavRoute.Home.route) { homeBackStackEntry ->
            val homeViewModel: com.jaac.avoqado_tpv.core.presentation.viewmodels.HomeViewModel = hiltViewModel()
            val homeContext = LocalContext.current
            val homeCoroutineScope = rememberCoroutineScope()
            fun launchHomeAction(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = homeCoroutineScope.launch {
                val window = com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutionWindow
                window.beginAction()
                try { block() } finally { window.endAction() }
            }
            val envioDePagoRapido = remember { EnvioDePagoRapido(NavRoute.Home.route) }


            // Refresh attendance when returning from TimeclockScreen
            val refreshAttendance = homeBackStackEntry.savedStateHandle
                .get<Boolean>("refreshAttendance") == true
            if (refreshAttendance) {
                homeBackStackEntry.savedStateHandle.remove<Boolean>("refreshAttendance")
                LaunchedEffect(Unit) {
                    homeViewModel.refreshAttendance()
                }
            }

            // 🔧 SDK Initialization for Serialized Sale ("Vender" button)
            // Get InitializationManager to await SDK init before navigating to payment flow
            val initializationManager = remember {
                val entryPoint = EntryPointAccessors.fromApplication(
                    homeContext.applicationContext,
                    AppNavigationEntryPoint::class.java
                )
                entryPoint.initializationManager()
            }
            var isInitializingSdk by remember { mutableStateOf(false) }

            // 📨 Fetch message history when WelcomeScreen is shown
            LaunchedEffect(Unit) {
                tpvMessageViewModel.fetchMessageHistory()
            }

            // 🔧 Loading overlay for SDK initialization
            Box(modifier = Modifier.fillMaxSize()) {
            val estadoDeFolios by vigiaDeFolios.estado.collectAsStateWithLifecycle()
            val cuentasPorSubir by remember { kioskEntryPoint.cuentasPorSubir().deEstaSucursal }.collectAsStateWithLifecycle(emptyList())
            WelcomeScreen(
                cuentasPorSubir = cuentasPorSubir,
                onRefreshConnection = { connectionViewModel.forceCheck() },
                estadoDeFolios = estadoDeFolios,
                onNavigateToFolios = { navController.navigate(NavRoute.PorPagar.route) { launchSingleTop = true } },
                onNavigateToCuentas = { navController.navigate(NavRoute.CuentasPorCobrar.route) { launchSingleTop = true } },
                onStartPaymentWithAmount = { amount ->
                    // D667: la hoja de Pago rápido del Inicio tenía el mismo hueco (otro «Cobrar» mientras se prepara la PAX).
                    val soloEfectivo = pagoRapidoVaEnSoloEfectivo()
                    val lanzado = envioDePagoRapido.lanzar(sinEspera = soloEfectivo) { turno ->
                        launchHomeAction action@ {
                            if (!soloEfectivo && !awaitPaxPaymentReady(homeContext, initializationManager, "Welcome fast payment")) {
                                return@action
                            }
                            Timber.d("[PERF] NAV: Welcome → PaymentScreen START (nexgo=${isAppToAppPayment()}, soloEfectivo=$soloEfectivo)")
                            envioDePagoRapido.abrir(turno, navController, getPaymentRoute(), amount, soloEfectivo)
                        }
                    }
                    if (!lanzado) avisarQueYaSeAbreUnCobro(homeContext)
                },
                onNavigateToShifts = {
                    Timber.d("[PERF] NAV: Welcome → Shifts START")
                    navController.navigate(NavRoute.Shifts.route)
                },
                onNavigateToTables = {
                    // 🪑 Mesas (Plan C, Task 6) — plano en vivo, sin costura de
                    // pago (no necesita esperar al SDK del PAX), a diferencia de
                    // Órdenes/Pago rápido que sí lo hacen.
                    Timber.d("[PERF] NAV: Welcome → Tables START")
                    navController.navigate(NavRoute.Tables.route)
                },
                onNavigateToCheckout = {
                    // Phase 2: open Checkout without awaiting PAX init. The PAX
                    // gate moves to the Cobrar → PaymentScreen transition in Phase 5.
                    Timber.d("[PERF] NAV: Welcome → Checkout START")
                    navController.navigate(NavRoute.Checkout.route)
                },
                onNavigateToReports = {
                    // Navigate to Reports screen
                    navController.navigate(NavRoute.Reports.route)
                },
                onNavigateToPayments = {
                    launchHomeAction action@ {
                        if (!awaitPaxPaymentReady(homeContext, initializationManager, "Welcome payments/refunds")) {
                            return@action
                        }
                        navController.navigate(NavRoute.Payments.route)
                    }
                },
                onNavigateToSupport = {
                    // Navigate to Support screen
                    navController.navigate(NavRoute.Support.route)
                },
                onNavigateToSettings = {
                    // Navigate to Settings screen
                    navController.navigate(NavRoute.Settings.route)
                },
                onNavigateToSelfUpdate = {
                    navController.navigate(NavRoute.SelfUpdate.route)
                },
                onNavigateToSuperAdmin = {
                    // Navigate to SuperAdmin screen
                    navController.navigate(NavRoute.SuperAdmin.route)
                },
                onNavigateToSerializedSale = {
                    // 📱 Vender flow: Await Blumon SDK initialization, then navigate
                    // This ensures SDK is ready before user scans barcode and proceeds to payment
                    launchHomeAction action@ {
                        isInitializingSdk = true
                        Timber.d("🔧 [Vender] Awaiting Blumon SDK initialization...")

                        if (!awaitPaxPaymentReady(homeContext, initializationManager, "Serialized sale entry")) {
                            isInitializingSdk = false
                            return@action
                        }

                        Timber.d("✅ [Vender] SDK ready - navigating to SerializedSale")
                        isInitializingSdk = false
                        navController.navigate(NavRoute.SerializedSale.route)
                    }
                },
                onNavigateToInventoryRegister = {
                    // 📦 Navigate to Serialized Inventory Register screen (Alta flow)
                    navController.navigate(NavRoute.SerializedInventoryRegister.route)
                },
                onNavigateToMySales = {
                    // 📊 Navigate to My Sales screen (promoter sales history)
                    navController.navigate(NavRoute.MySales.route)
                },
                onNavigateToMyCommissions = {
                    // 💰 Navigate to My Commissions screen (promoter cash-out balance + withdrawal)
                    navController.navigate(NavRoute.MyCommissions.route)
                },
                onNavigateToMisSims = {
                    // 📱 Navigate to Mis SIMs screen (promoter SIM custody inbox)
                    navController.navigate(NavRoute.MisSims.route)
                },
                onNavigateToMessages = {
                    navController.navigate(NavRoute.Messages.route)
                },
                onNavigateToTrainings = {
                    navController.navigate(NavRoute.Trainings.route)
                },
                onNavigateToPendingVerifications = {
                    navController.navigate("pending_verifications")
                },
                onNavigateToTimeclock = {
                    // ⏱ Navigate to Timeclock from WelcomeScreen (fromHome=true, auto clock-in)
                    val pin = secureStorage.getStaffPin()
                    val vId = secureStorage.getVenueId() ?: ""
                    if (pin != null && vId.isNotEmpty()) {
                        Timber.d("⏱ WelcomeScreen → Timeclock (fromHome=true, autoAction=clockIn)")
                        navController.navigate(NavRoute.Timeclock.createRoute(vId, pin, fromHome = true, autoAction = "clockIn"))
                    } else {
                        Timber.w("⚠️ No stored PIN or venueId for timeclock navigation")
                    }
                },
                onNavigateToTimeclockForClockOut = {
                    // ⏱ Navigate to Timeclock for clock-out from WelcomeScreen (fromHome=true, auto clock-out)
                    val pin = secureStorage.getStaffPin()
                    val vId = secureStorage.getVenueId() ?: ""
                    if (pin != null && vId.isNotEmpty()) {
                        Timber.d("⏱ WelcomeScreen → Timeclock for clock-out (fromHome=true, autoAction=clockOut)")
                        navController.navigate(NavRoute.Timeclock.createRoute(vId, pin, fromHome = true, autoAction = "clockOut"))
                    } else {
                        Timber.w("⚠️ No stored PIN or venueId for timeclock navigation")
                    }
                },
                onLogout = {
                    // ✅ Square/Toast Pattern: DO NOT stop heartbeat on logout
                    //
                    // Why? This prevents deadlock:
                    // 1. If we stop heartbeat here → No heartbeats sent after logout
                    // 2. Backend marks terminal INACTIVE after 2 min without heartbeats
                    // 3. User tries to login → Would fail if backend blocked INACTIVE
                    // 4. Terminal can't recover because heartbeat doesn't start until login
                    //
                    // Solution: Keep heartbeat running even after logout
                    // - Backend can still monitor terminal health (online/offline)
                    // - User can login anytime (terminal recovers from INACTIVE automatically)
                    // - Matches Square/Toast pattern: heartbeat independent of login state
                    //
                    // HeartbeatScheduler.stop(context) ← REMOVED (was causing deadlock)

                    // 📍 Promoter tracking DOES stop with the session (privacy) — unlike heartbeat
                    PromoterLocationScheduler.stop(context)

                    // Clear session
                    homeViewModel.logout()

                    // Navigate back to login
                    navController.navigate(NavRoute.Login.route) {
                        popUpTo(NavRoute.Home.route) { inclusive = true }
                    }
                },
                messageHistory = tpvMessageState.messageHistory,
                isLoadingMessageHistory = tpvMessageState.isLoadingHistory,
                onMessageClick = { tpvMessageViewModel.selectMessage(it) },
                isDarkMode = isDarkMode,
                onDarkModeToggle = onThemeToggle
            )

                // 🔧 Loading overlay while awaiting Blumon SDK initialization
                if (isInitializingSdk) {
                    AvoqadoLoadingOverlay(message = "Inicializando Blumon...", modifier = Modifier.consumirToques())
                }
            } // End Box
        }

        // 🧾 «Pedidos por pagar» (tienda híbrida): folios por pagar y por entregar. «Cobrar» abre el cobro de siempre de una
        // cuenta existente, con lo que falta (nunca el total) y la llave `folio`; nunca pasa por «Órdenes», que deja imprimir la
        // comanda antes de pagar.
        composable(NavRoute.PorPagar.route) { porPagarEntry ->
            val porPagarViewModel: com.jaac.avoqado_tpv.features.onlineorders.presentation.PorPagarViewModel = hiltViewModel()
            // Volvió de un cobro que terminó: se ve la lista (el folio ya pasó a «Por entregar»), no el folio cobrado.
            // Suspende hasta abrir el cobro: «Cobrar» sigue ocupado mientras se prepara el lector. true = la pantalla de cobro SÍ se abrió
            // (si el lector no se inicializó, «Ya llegó» avisa que no se pudo confirmar).
            val abrirCobroDelFolio: suspend (com.jaac.avoqado_tpv.features.onlineorders.presentation.AperturaDeCobro) -> Boolean = abrir@{ apertura ->
                    if (!awaitPaxPaymentReady(context, initializationManager, "Folio payment")) return@abrir false
                    // Un segundo toque mientras se preparaba el lector no abre otro cobro.
                    if (navController.currentDestination?.route != NavRoute.PorPagar.route) return@abrir false
                    navController.currentBackStackEntry?.savedStateHandle?.let { handle ->
                        clearPaymentArgs(handle)
                        handle["initialAmount"] = apertura.initialAmount
                        handle["orderId"] = apertura.orderId
                        handle["orderNumber"] = apertura.orderNumber
                        handle["splitType"] = apertura.splitType
                        // La cuenta del folio vive sólo en el servidor (no en la base del aparato), como la del cobro remoto.
                        handle["skipLocalOrderValidation"] = true
                        handle["folio"] = apertura.folio
                    }
                    Timber.d("🧾 [Folios] Cobro del folio ${apertura.orderNumber}: falta ${apertura.initialAmount} | nexgo=${isAppToAppPayment()}")
                    navController.navigate(getPaymentRoute())
                    true
            }
            LaunchedEffect(Unit) {
                if (porPagarEntry.savedStateHandle.remove<Boolean>(FOLIO_COBRADO) == true) porPagarViewModel.cobroTerminado()
                // Parte 2 (mockup 2e·3): el saldo no alcanzó; se abre el cobro de siempre por lo que falta AHORA (se relee el folio).
                porPagarEntry.savedStateHandle.remove<Long>(COBRAR_RESTO_CON_SALDO)?.let { pagado ->
                    porPagarViewModel.cobrarResto(pagado) { abrirCobroDelFolio(it) }
                }
            }
            com.jaac.avoqado_tpv.features.onlineorders.presentation.PorPagarScreen(
                onBack = { navController.safePopBackStack() },
                onCobrar = abrirCobroDelFolio,
                // Parte 2 (P2): sin lector de por medio; el folio ya se releyó y no tiene dinero sin confirmar.
                onUsarSaldo = saldo@{ apertura ->
                    if (navController.currentDestination?.route != NavRoute.PorPagar.route) return@saldo
                    navController.currentBackStackEntry?.savedStateHandle?.set(APERTURA_DE_SALDO, apertura)
                    navController.navigate(NavRoute.SaldoDeRegalo.route)
                },
                viewModel = porPagarViewModel,
            )
        }

        // hz:0e9fdf20:D11: «Cuentas por cobrar». Abre el cobro de siempre de una cuenta que ya existe, como Mesas: por TODO lo que falta. Sin
        // `skipLocalOrderValidation`: sin `folio`, esa llave la marcaría como venta de una SIM.
        composable(NavRoute.CuentasPorCobrar.route) {
            com.jaac.avoqado_tpv.features.cuentas.presentation.CuentasPorCobrarScreen(
                onBack = { navController.safePopBackStack() },
                onCobrar = abrir@{ cuenta ->
                    if (!awaitPaxPaymentReady(context, initializationManager, "Cuenta por cobrar")) return@abrir
                    // Se salió de la lista mientras se preparaba el lector: no se abre el cobro encima de otra pantalla.
                    if (navController.currentDestination?.route != NavRoute.CuentasPorCobrar.route) return@abrir
                    navController.currentBackStackEntry?.savedStateHandle?.let { handle ->
                        clearPaymentArgs(handle)
                        handle["initialAmount"] = cuenta.falta.toPlainString()
                        handle["orderId"] = cuenta.id
                        handle["orderNumber"] = cuenta.orderNumber
                        handle["splitType"] = com.jaac.avoqado_tpv.features.payment.domain.model.SplitType.FULLPAYMENT.value
                        handle["entryPoint"] = ENTRADA_CUENTAS
                    }
                    Timber.i("🧾 [Cuentas] Cobro de la cuenta ${cuenta.id}: falta ${cuenta.falta}")
                    navController.navigate(getPaymentRoute())
                },
                onRegresarACobrar = {
                    // En lugar de la lista: «Atrás» sale al Inicio, como desde «Cobrar».
                    if (navController.currentDestination?.route == NavRoute.CuentasPorCobrar.route) {
                        navController.navigate(NavRoute.Checkout.route) { popUpTo(NavRoute.CuentasPorCobrar.route) { inclusive = true } }
                    }
                },
            )
        }

        // 🎁 Tienda híbrida, parte 2 (P2): «Saldo o tarjeta de regalo» al cobrar un folio. El cobro con saldo vive en su repositorio
        // (guardado ANTES de mandarlo); aquí sólo se decide a dónde se regresa.
        composable(NavRoute.SaldoDeRegalo.route) { saldoEntry ->
            val apertura = remember(saldoEntry) {
                navController.previousBackStackEntry?.savedStateHandle
                    ?.get<com.jaac.avoqado_tpv.features.onlineorders.presentation.AperturaDeCobro>(APERTURA_DE_SALDO)
            }
            if (apertura == null) {
                LaunchedEffect(Unit) { navController.safePopBackStack() }
            } else {
                com.jaac.avoqado_tpv.features.giftcards.presentation.SaldoDeRegaloScreen(
                    apertura = apertura,
                    onSalir = { navController.safePopBackStack() },
                    onPagado = { volverALosFolios(navController, vigiaDeFolios, cobrado = true) },
                    onFalta = { pagado ->
                        runCatching { navController.getBackStackEntry(NavRoute.PorPagar.route) }
                            .onSuccess { it.savedStateHandle[COBRAR_RESTO_CON_SALDO] = pagado }
                        if (!navController.popBackStack(NavRoute.PorPagar.route, inclusive = false)) navController.safePopBackStack()
                    },
                )
            }
        }

        // Fast Payment Entry Screen - Dedicated screen for amount input
        composable(NavRoute.FastPaymentEntry.route) {
            val fastPaymentScope = rememberCoroutineScope()
            // D667: un «Cobrar» a la vez, y el cobro sólo se abre si Pago rápido sigue arriba.
            val envio = remember { EnvioDePagoRapido(NavRoute.FastPaymentEntry.route) }
            FastPaymentEntryScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onAmountSubmit = { amount ->
                    // Sólo efectivo no espera al lector: no pasa por el candado (D667, Codex r1 #1).
                    val soloEfectivo = pagoRapidoVaEnSoloEfectivo()
                    val lanzado = envio.lanzar(sinEspera = soloEfectivo) { turno ->
                        fastPaymentScope.launch {
                            if (!soloEfectivo && !awaitPaxPaymentReady(context, initializationManager, "Fast payment entry")) {
                                return@launch
                            }
                            envio.abrir(turno, navController, getPaymentRoute(), amount, soloEfectivo)
                        }
                    }
                    if (!lanzado) avisarQueYaSeAbreUnCobro(context)
                }
            )
        }

        // Unified Checkout — Phase 5: routes "Cobrar" to PaymentScreen for both
        // the FAST flow (only custom amounts → just amount in savedStateHandle)
        // and the ORDER flow (catalog products → backend Order created, then
        // amount + orderId + orderNumber forwarded to Payment).
        composable(NavRoute.Checkout.route) { entradaDeVenta ->
            val checkoutScope = rememberCoroutineScope()
            // D36: un retiro que quedó anotado sin red sale al volver a abrir Cobrar.
            LaunchedEffect(Unit) { retiroDeVentaSinCobro.reintentarPendientes() }
            // D671: un «Cobrar» a la vez mientras se prepara el lector, y el cobro sólo se abre si Cobrar sigue arriba.
            val envio = remember { EnvioDePagoRapido(NavRoute.Checkout.route) }
            CheckoutScreen(
                // Sólo si Cobrar sigue arriba: la pregunta al salir no debe quitar un cobro que se acaba de abrir.
                onNavigateBack = { navController.regresarDe(entradaDeVenta) },
                // D671: aquí no hay pregunta antes de preparar la venta (Codex r1 #1): con el SERVIDOR caído ese segundo toque es el
                // que pasa a venta local en sólo efectivo, sin esperar al lector. El mismo carrito vuelve a dar la misma orden
                // (`externalId`), así que el toque que el candado ignora no deja otra.
                onNavigateToPayment = { payload ->
                    // 💵 D2 «Cobrar sin red» (21-oct-2026): con el lector de Blumon sin preparar (sin red no
                    // termina) y la tarjeta sin red según la MISMA regla del toque de «Tarjeta» (tarjetaSinRed),
                    // el cobro va en sólo efectivo y NO espera al lector (antes ni el efectivo pasaba). Con red,
                    // igual que hoy: se espera. Con el lector ya listo no hace falta: la pantalla decide sola.
                    // 💵 C2b: una venta local (sin red, o el servidor no contestó) va SIEMPRE en sólo efectivo, y
                    // tampoco espera al lector: la tarjeta necesita internet.
                    val soloEfectivo = payload is com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.VentaLocal ||
                        cobrarSaltaElLector(
                            hayLectorBlumon = BuildConfig.ENABLE_PAX_SDK,
                            lectorListo = initializationManager.isInitialized.value,
                            tarjetaSinRed = tarjetaSinRed(
                                requiereServidorDeAvoqado = tpvSettingsRepository.getCurrentSettings().requireAvoqadoServerForCardPayment,
                                // Un cobro de Cobrar sin orden (sólo importes); con productos hay orden.
                                esCobro = payload is com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.Fast,
                                hayInternet = connectionStateManager.hasInternet(),
                                conexionCompleta = connectionStateManager.isFullyConnected(),
                            ),
                        )
                    // D36: la venta ya existe en el SERVIDOR; si su pantalla de cobro nunca abre, se pide retirarla. Cobrar olvida la llave
                    // al confirmar la orden, así que cada toque es OTRA orden: la que no abre nunca la abre nadie más (Codex r2 #1).
                    val orden = (payload as? com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.Order)?.orderId
                    val lanzado = abrirUnSoloCobro(
                        envio, checkoutScope, navController, getPaymentRoute(), soloEfectivo,
                        lectorListo = {
                            // La cajera sale de Cobrar mientras se espera el lector (la corrutina se cancela), o el lector no queda listo.
                            val listo = try {
                                awaitPaxPaymentReady(context, initializationManager, "Checkout payment")
                            } catch (salio: kotlinx.coroutines.CancellationException) {
                                if (orden != null) retiroDeVentaSinCobro.alRegresarSinCobrar(secureStorage.getVenueId(), orden)
                                throw salio
                            }
                            if (!listo && orden != null) retiroDeVentaSinCobro.alRegresarSinCobrar(secureStorage.getVenueId(), orden)
                            listo
                        },
                        // D671 (Codex r2 #1 y #2): otro toque mientras uno espera, un turno viejo o el cobro del POS arriba.
                        alNoAbrirse = {
                            if (orden != null) retiroDeVentaSinCobro.alRegresarSinCobrar(secureStorage.getVenueId(), orden)
                        },
                    ) { handle ->
                        escribirArgumentosDeCobrar(handle, payload, soloEfectivo)
                        Timber.d("💳 Checkout → Payment: origin=${payload.origin} amount=${payload.amountPesosString}")
                    }
                    if (!lanzado) avisarQueYaSeAbreUnCobro(context)
                },
            )
        }

        // 🪑 Mesas — Plan C, Task 6. NEW module (`features/tables/`), isolated
        // from the legacy `FloorPlanCanvasScreen` above: no shared imports, no
        // shared ViewModel, no shared Room tables (D-3 of the design spec).
        // The canvas here is READ-ONLY (no edit mode, no drag) — the legacy
        // screen above is a plano EDITOR; this one only operates it.
        composable(NavRoute.Tables.route) { entradaDeMesas ->
            TablesScreen(
                onNavigateBack = {
                    navController.regresarDe(entradaDeMesas)
                },
                onNavigateToTableOrder = {
                    navController.abrirCuentaDeLaMesa()
                },
                onNavigateToTableMenu = {
                    navController.abrirMenuDeLaMesa()
                },
                onNavigateToTableCheckout = {
                    navController.abrirCobroDeLaMesa()
                },
            )
        }

        // 🪑 Mesas — Plan C, Task 7. TableOrderScreen/TableMenuScreen: rondas.
        // Sin argumentos de ruta — leen la mesa activa de TableSession
        // (singleton), igual criterio que TablesScreen arriba.
        composable(NavRoute.TableOrder.route) { entradaDeLaCuenta ->
            TableOrderScreen(
                enviarRonda = entradaDeLaCuenta.savedStateHandle.getStateFlow(CLAVE_ENVIAR_RONDA, false).collectAsStateWithLifecycle().value,
                alAtenderEnviarRonda = { entradaDeLaCuenta.savedStateHandle[CLAVE_ENVIAR_RONDA] = false },
                onNavigateBack = {
                    navController.regresarDe(entradaDeLaCuenta)
                },
                // Igual que «atrás»: la cuenta que ya se está yendo no abre nada.
                onAddProducts = {
                    if (navController.currentBackStackEntry == entradaDeLaCuenta) navController.navigate(NavRoute.TableMenu.route)
                },
                onNavigateToCheckout = {
                    if (navController.currentBackStackEntry == entradaDeLaCuenta) navController.navigate(NavRoute.TableCheckout.route)
                },
            )
        }

        composable(NavRoute.TableMenu.route) { entradaDelMenu ->
            TableMenuScreen(
                onNavigateBack = {
                    navController.regresarDe(entradaDelMenu)
                },
                // Se marca sólo si de verdad regresó a la cuenta: un segundo toque mientras el menú se va no manda nada ni sale de la mesa.
                onEnviarRonda = {
                    val cuenta = navController.previousBackStackEntry
                    if (navController.regresarDe(entradaDelMenu)) {
                        cuenta?.savedStateHandle?.set(CLAVE_ENVIAR_RONDA, true)
                    }
                },
            )
        }

        // 🪑 Mesas — Plan C, Task 8. La costura hacia "Cobrar". EFECTIVO se
        // resuelve DENTRO de TableCheckoutScreen (nunca navega). TARJETA
        // entrega un CardChargeRequest aquí, que se traduce a las MISMAS
        // claves de savedStateHandle que SplitByProductScreen/
        // SplitByPersonScreen ya usan, antes de navegar a getPaymentRoute() —
        // "Cobrar" en sí (PaymentScreen/AngelPayPaymentScreen/PaymentViewModel)
        // NUNCA se toca desde aquí. entryPoint="tables" es lo que le permite a
        // los dos composables de arriba (Payment/AngelPayPayment) distinguir
        // este cobro y liberar la mesa correcta al terminar.
        composable(NavRoute.TableCheckout.route) { entradaDeCobrar ->
            TableCheckoutScreen(
                onNavigateBack = {
                    navController.regresarDe(entradaDeCobrar)
                },
                // hz:80ad6cb1:D2 (dirección A tras Codex c-r7, founder 14-dic): «Tarjeta» no espera al sistema de pagos de la PAX. Si no
                // está listo, la pantalla avisa y lo prepara en segundo plano (sin el aviso «Preparando…», que ya lo dice ella).
                terminalLista = { !hayLectorQueEsperar(BuildConfig.ENABLE_PAX_SDK, cuentasDePago) || initializationManager.isInitialized.value },
                prepararTerminal = {
                    awaitPaxPaymentReady(
                        context,
                        initializationManager,
                        "Table checkout card payment",
                        showPreparingToast = false,
                        mensajeDeFalla = SISTEMA_DE_PAGOS_NO_SE_PREPARO,
                    )
                },
                // hz:80ad6cb1:D2 (Codex c-r8 #1): «Cobrar» se cerró sin mostrar «Método de Pago»: la propina vuelve a la casilla.
                tarjetaNoAbrio = entradaDeCobrar.savedStateHandle.getStateFlow(CLAVE_TARJETA_NO_ABRIO, false)
                    .collectAsStateWithLifecycle().value,
                alAtenderTarjetaNoAbrio = { entradaDeCobrar.savedStateHandle[CLAVE_TARJETA_NO_ABRIO] = false },
                onProceedToCardPayment = { request, entregado, noSalio ->
                    run {
                        // D9 (Codex r1 #1): la casilla de propina sólo se vacía si «Cobrar» de verdad recibió la
                        // solicitud. Si la terminal no estaba lista (o algo corta esto), la propina se queda escrita.
                        var salio = false
                        try {
                            // hz:80ad6cb1:D2 (Codex c-r5 #4, c-r7 #4): sólo con la terminal lista y «Cobrar mesa» al frente (la pantalla
                            // ya avisó si el sistema de pagos se cayó al revisar; esto es el último candado, en el mismo instante).
                            if ((hayLectorQueEsperar(BuildConfig.ENABLE_PAX_SDK, cuentasDePago) && !initializationManager.isInitialized.value) ||
                                navController.currentBackStackEntry != entradaDeCobrar ||
                                !entradaDeCobrar.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                            ) {
                                return@run
                            }
                            entradaDeCobrar.savedStateHandle.apply {
                                set("initialAmount", request.amount.toPlainString())
                                set("orderId", request.orderId)
                                request.orderNumber?.let { set("orderNumber", it) }
                                set("entryPoint", "tables")
                                set("splitType", request.splitType.wireValue)
                                request.equalPartsPartySize?.let { set("equalPartsPartySize", it) }
                                request.equalPartsPayedFor?.let { set("equalPartsPayedFor", it) }
                                if (request.paidProductIds.isNotEmpty()) {
                                    set("paidProductIds", request.paidProductIds)
                                }
                                // D9 (12-nov): la propina que escribió el mesero se cobra y «Cobrar» ya no la vuelve a
                                // preguntar. Llave PROPIA de Mesas: el cobro remoto del POS (`externalTipCents`) no cambia.
                                val propinaEnCentavos = request.propinaEnCentavos
                                if (propinaEnCentavos != null) {
                                    set(CLAVE_PROPINA_YA_ELEGIDA, propinaEnCentavos)
                                } else {
                                    remove<Long>(CLAVE_PROPINA_YA_ELEGIDA)
                                }
                            }
                            Timber.d("🪑 [Navigation] Mesas → Cobrar: orden=${request.orderId} monto=${request.amount} propina=${request.tipAmount} split=${request.splitType}")
                            navController.navigate(getPaymentRoute())
                            salio = true
                            entregado()
                        } finally {
                            if (!salio) noSalio()
                        }
                    }
                },
                onPaymentFinished = {
                    // 🔴 Bug real en hardware (ver KDoc de TableCheckoutScreen):
                    // un salto ATÓMICO hasta Tables, en vez de dos
                    // safePopBackStack() sucesivos desde dos pantallas — el
                    // segundo se perdía por el debounce global de
                    // SafeNavigationHelper y dejaba una pantalla en blanco
                    // permanente tras un cobro en efectivo que saldaba la cuenta.
                    navController.popBackStack(NavRoute.Tables.route, false)
                    Timber.d("🪑 [Navigation] Mesas: cobro completado — de vuelta al plano en un solo salto")
                },
                onCuentaNueva = { navController.volverAEntrarACobrar(entradaDeCobrar) },
            )
        }

        // Shifts Screen - Shift management (open/close shifts)
        composable(NavRoute.Shifts.route) {
            com.jaac.avoqado_tpv.features.shift.presentation.ShiftScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                }
            )
        }

        // Payment Screen - EMV chip card payment with online authorization
        composable(NavRoute.Payment.route) { backStackEntry ->
            // 🔐 SECURITY: Require authentication before processing payments
            // This prevents payments without backend recording (Blumon succeeds, but no receipt)
            LaunchedEffect(Unit) {
                // D20: con la salida al PIN aplazada (Android recreó la pantalla con el «Aprobado» a la vista), el PIN lo pone
                // la salida pendiente cuando la cajera sale del resultado, no esta revisión.
                if (!secureStorage.isAuthenticated() && salidaAlPinPendiente == null) {
                    Timber.w("⚠️ [Payment] User not authenticated - redirecting to login")
                    navController.navigate(NavRoute.Login.route) {
                        popUpTo(NavRoute.Home.route) { inclusive = false }
                    }
                }
            }

            // 🔴 D.7 (2026-09-11): los argumentos del cobro se leen UNA vez, de la entrada PROPIA.
            // Antes se releían del `previousBackStackEntry` en cada recomposición; ese valor se
            // calcula contra el TOPE actual, así que la pantalla que salía se llevaba los
            // argumentos del cobro siguiente (camino 1), y salir con el atrás del sistema dejaba
            // los de una solicitud remota pegados en el lanzador para el próximo cobro local
            // (camino 2). [congelarArgumentosDeCobro] los copia a esta entrada y los borra del
            // lanzador en el mismo paso, así que ninguna salida puede dejarlos atrás.
            // 💵 D2 (21-oct-2026): se congelan ANTES de la compuerta del lector, que necesita saber
            // si el cobro va en sólo efectivo.
            val argumentosDelCobro = remember(backStackEntry) {
                congelarArgumentosDeCobro(
                    propio = backStackEntry.savedStateHandle,
                    lanzador = navController.previousBackStackEntry?.savedStateHandle,
                )
            }
            // 💵 D2 «Cobrar sin red»: el efectivo no espera al lector de Blumon; la tarjeta sí, como hoy.
            val soloEfectivo = argumentosDelCobro.get<Boolean>("soloEfectivo") ?: false
            // 🧾 hz:nube0000:na572d47 (24-nov): esta espera se revisa en cada dibujo, y la renovación diaria del SDK puede apagar
            // «lector listo» con el recibo «Total pagado» a la vista: lo tapaba y, si la preparación fallaba, regresaba sola al carrito
            // de la venta ya cobrada. Antes de cobrar sigue igual (D36); con un cobro hecho en esta pantalla ya no vuelve, tampoco a media
            // salida de Mesas («Nueva Orden» pasa a Idle, Codex r3). Con la pantalla ya mostrada su ViewModel ya existe y su estado se lee
            // aquí mismo: el valor ACTUAL (no espera a que la suscripción lo entregue, Codex r5 #2) y la suscripción, para volver a dibujar
            // y fijar la marca. Las marcas viven con la composición, no se guardan: tras recrear la actividad el ViewModel es otro y nace
            // en Idle, y la espera vuelve a ser la de siempre (Codex r5 #1).
            var pantallaYaMostrada by remember { mutableStateOf(false) }
            var cobroHechoEnEstaEntrada by remember { mutableStateOf(false) }
            val cobroHechoAhora = if (pantallaYaMostrada) {
                val vmDeLaPantalla: PaymentViewModel = hiltViewModel()
                val entregado by vmDeLaPantalla.state.collectAsStateWithLifecycle()
                vmDeLaPantalla.state.value.yaCobro() || entregado.yaCobro()
            } else {
                false
            }
            SideEffect { if (cobroHechoAhora) cobroHechoEnEstaEntrada = true }

            if (rutaDePagoEsperaAlLector(
                    hayLectorBlumon = hayLectorQueEsperar(BuildConfig.ENABLE_PAX_SDK, cuentasDePago),
                    lectorListo = isBlumonSdkInitialized,
                    soloEfectivo = soloEfectivo,
                    yaCobro = cobroHechoEnEstaEntrada || cobroHechoAhora,
                )
            ) {
                // D36 (Codex r2 #1): al salir de aquí NO se pide retirar. Esta espera también vuelve a salir DESPUÉS de tocar Tarjeta
                // (la reparación del lector lo marca «no listo» antes de escribir la libreta): la venta queda como hoy.
                // 📡 hz:1450a1e9:D3: un cobro de la tablet que se va SIN pantalla (el lector no se preparó, o «Atrás» mientras se
                // preparaba: Codex r1 #2) no tiene ViewModel que conteste al morir (D26): se contesta aquí, como la admisión con el
                // lector no listo. Con la pantalla ya mostrada contesta ella.
                val yaContesto = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
                val cobroDelPosSinPantalla = if (pantallaYaMostrada) null else argumentosDelCobro.get<String>("socketRequestId")
                val contestarAlPos: () -> Unit = {
                    if (cobroDelPosSinPantalla != null && yaContesto.compareAndSet(false, true)) {
                        com.jaac.avoqado_tpv.core.remotepayment.contestarCobroDelPosSinPantalla(socketManager, remotePaymentCoordinator, cobroDelPosSinPantalla)
                    }
                }
                // Codex r2 #2: sólo en ese cobro. En los demás (TPV SOLA, o la espera que vuelve tras tocar Tarjeta) «Atrás» sigue
                // siendo el del NavHost.
                androidx.activity.compose.BackHandler(enabled = cobroDelPosSinPantalla != null) {
                    contestarAlPos()
                    navController.popBackStack()
                }
                // hz:80ad6cb1:D2 (Codex c-r8 #1, c-r9 #3 y #4): desde Mesas, si «Método de Pago» nunca se mostró en ESTA entrada, no se espera
                // a la PAX: «Cobrar mesa» vuelve al instante con su propina y su aviso (esperar dejaba abrir «Método de Pago» sola con el
                // importe de antes). La marca vive en la entrada (no en la composición): una pantalla recreada no se toma por nueva.
                val desdeMesasSinPantalla = !pantallaYaMostrada &&
                    backStackEntry.savedStateHandle.get<Boolean>(CLAVE_PANTALLA_DE_PAGO_YA_MOSTRADA) != true &&
                    argumentosDelCobro.get<String>("entryPoint") == "tables"
                LaunchedEffect(Unit) {
                    val ready = !desdeMesasSinPantalla && awaitPaxPaymentReady(
                        context,
                        initializationManager,
                        "Payment route",
                        mensajeDeFalla = MENSAJE_SISTEMA_DE_PAGOS_NO_INICIALIZADO,
                    )
                    if (!ready) {
                        contestarAlPos()
                        if (desdeMesasSinPantalla) navController.previousBackStackEntry?.savedStateHandle?.set(CLAVE_TARJETA_NO_ABRIO, true)
                        val popped = navController.safePopBackStack()
                        if (!popped) {
                            navController.navigate(NavRoute.Home.route) {
                                popUpTo(NavRoute.Home.route) { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    }
                }
                AvoqadoLoadingOverlay(message = "Preparando sistema de pagos...", modifier = Modifier.consumirToques())
                return@composable
            }

            // Get initial amount from previous screen (if coming from Home with amount)
            val initialAmount = argumentosDelCobro.get<String>("initialAmount")

            // 🧪 Get skipReview flag (test payment from SuperAdmin)
            val skipReview = argumentosDelCobro.get<Boolean>("skipReview") ?: false
            // 📡 Remote payment inputs (socket-routed charge from another POS)
            val externalTipCents = argumentosDelCobro.get<Long>("externalTipCents")
            val externalRating = argumentosDelCobro.get<Int>("externalRating")
            val externalSkipReview = argumentosDelCobro.get<Boolean>("externalSkipReview") ?: false
            // 🪑 D9: la propina que el mesero escribió en Mesas (sólo la pone TableCheckout).
            val propinaYaElegidaCents = argumentosDelCobro.get<Long>(CLAVE_PROPINA_YA_ELEGIDA)

            // 🆕 Get order details (if coming from MenuScreen with order)
            val orderId = argumentosDelCobro.get<String>("orderId")
            val orderNumber = argumentosDelCobro.get<String>("orderNumber")
            val tableId = argumentosDelCobro.get<String>("tableId")
            // 🛒 Source identifier — when "checkout", post-success "Nueva Orden"
            // / "Nuevo Pago" route back to the unified Cart instead of the
            // legacy MenuScreen / FastPaymentEntry.
            val entryPoint = argumentosDelCobro.get<String>("entryPoint")
            val cameFromCheckout = entryPoint == "checkout"
            // 🪑 Mesas (Plan C, Task 8) — TableCheckoutScreen tagged this charge.
            // "Nueva Orden"/"Continuar pagando" must return to the Mesas module,
            // never the unified Cart or legacy Menu — see the two branches below.
            val cameFromTables = entryPoint == "tables"
            val cameFromCuentas = entryPoint == ENTRADA_CUENTAS  // hz:0e9fdf20:D11: al terminar se vuelve a su lista, que se relee
            // 📱 SERIALIZED SALE: Skip local order validation (order exists only on backend)
            val skipLocalOrderValidation = argumentosDelCobro.get<Boolean>("skipLocalOrderValidation") ?: false
            // 📱 PORTABILIDAD: Controls 1 vs 2 proof-of-sale photos
            val isPortabilidad = argumentosDelCobro.get<Boolean>("isPortabilidad") ?: false
            // 📱 SERIALIZED: Serial number (ICCID) and category name for receipt
            val serialNumber = argumentosDelCobro.get<String>("serialNumber")
            val categoryName = argumentosDelCobro.get<String>("categoryName")

            // ⭐ Split payment params (from SplitByPersonScreen or SplitByProductScreen)
            val splitType = argumentosDelCobro.get<String>("splitType")
            val equalPartsPartySize = argumentosDelCobro.get<Int>("equalPartsPartySize")
            val equalPartsPayedFor = argumentosDelCobro.get<Int>("equalPartsPayedFor")
            val paidProductIds = argumentosDelCobro.get<List<String>>("paidProductIds") ?: emptyList()

            // 💸 REFUND MODE PARAMS (from RefundConfirmationScreen)
            val isRefundMode = argumentosDelCobro.get<Boolean>("isRefundMode") ?: false
            val refundAmount = argumentosDelCobro.get<String>("refundAmount")
            val refundReason = argumentosDelCobro.get<String>("refundReason")
            val originalPaymentId = argumentosDelCobro.get<String>("originalPaymentId")
            val originalOrderId = argumentosDelCobro.get<String>("originalOrderId")
            val originalTotalAmount = argumentosDelCobro.get<String>("originalTotalAmount")
            val originalTipAmount = argumentosDelCobro.get<String>("originalTipAmount")
            val refundMerchantAccountId = argumentosDelCobro.get<String>("merchantAccountId")
            val refundBlumonSerialNumber = argumentosDelCobro.get<String>("blumonSerialNumber")
            // 🎫 CRITICAL: Blumon operation number for CancelIcc (from webhook, NOT SDK referenceNumber!)
            val originalOperationNumber = argumentosDelCobro.get<Int>("blumonOperationNumber")
            // 🏢 CRITICAL: Payment's venueId for refund API call (NOT auth context's venue!)
            val refundVenueId = argumentosDelCobro.get<String>("paymentVenueId")
            // 💸 Explicit tip-split override from RefundConfirmationScreen (null = backend default)
            val refundTipCents = argumentosDelCobro.get<Int>("tipRefundCents")
            // 🧾 Hito 3: con esto el motor propio encuentra su venta en la terminal.
            val originalReferenceNumber = argumentosDelCobro.get<String>("originalReferenceNumber")
            val alreadyRefunded = argumentosDelCobro.get<String>("alreadyRefundedAmount")

            // 💳 PAY-LATER CONTEXT PARAMS (from OrderListScreen/OrderDetailsBottomSheet)
            val wasPayLaterOrder = argumentosDelCobro.get<Boolean>("wasPayLaterOrder") ?: false
            val payLaterOrdersCount = argumentosDelCobro.get<Int>("payLaterOrdersCount") ?: 0

            // 🥝 KIOSK MODE PARAMS
            val isKioskPayment = argumentosDelCobro.get<Boolean>("isKioskPayment") ?: false

            // 📡 SOCKET PAYMENT SOURCE (for sending result back via Socket.IO)
            val paymentSourceStr = argumentosDelCobro.get<String>("paymentSource")
            val socketRequestId = argumentosDelCobro.get<String>("socketRequestId")
            val socketProcessedByStaffId = argumentosDelCobro.get<String>("socketProcessedByStaffId")
            // 🧾 Tienda híbrida: el cobro de un folio de «Pedidos por pagar». Al terminar o al volver, regresa a la lista.
            val folio = argumentosDelCobro.get<ComandaDeFolio>("folio")

            Timber.d("💳 [Payment] Pay-later context: wasPayLaterOrder=$wasPayLaterOrder, count=$payLaterOrdersCount, isKiosk=$isKioskPayment, source=$paymentSourceStr")

            // 🔌 Get TableRepository via Hilt EntryPoint for clearing tables post-payment
            val context = LocalContext.current
            val tableRepository = remember {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    AppNavigationEntryPoint::class.java
                )
                entryPoint.tableRepository()
            }
            // 🪑 Mesas (Plan C, Task 8) — same EntryPoint pattern, separate
            // repository/session (features/tables never shares state with the
            // legacy features/ordering TableRepository above).
            val tablesRepository = remember {
                EntryPointAccessors.fromApplication(context.applicationContext, AppNavigationEntryPoint::class.java)
                    .tablesRepository()
            }
            val tableSession = remember {
                EntryPointAccessors.fromApplication(context.applicationContext, AppNavigationEntryPoint::class.java)
                    .tableSession()
            }
            val coroutineScope = rememberCoroutineScope()
            // D36: el MISMO ViewModel que usaría la pantalla (el de esta entrada): la navegación lee si alguna vez intentó cobrar.
            val pagoVm: PaymentViewModel = hiltViewModel()
            SideEffect {
                pantallaYaMostrada = true
                backStackEntry.savedStateHandle[CLAVE_PANTALLA_DE_PAGO_YA_MOSTRADA] = true
            }

            val cobroDeMesa = rememberCobroDeMesa(navController, backStackEntry, pagoVm::yaSeIntentoCobrar)  // 🪑 hz:d9cc7052:D2

            PaymentScreen(
                viewModel = pagoVm,
                sesionCerrada = salidaAlPinPendiente != null,
                initialAmount = initialAmount,
                orderId = orderId,
                orderNumber = orderNumber,
                tableId = tableId,  // 🆕 Pass tableId to determine post-payment flow
                skipReview = skipReview,
                externalTipCents = externalTipCents,
                externalRating = externalRating,
                externalSkipReview = externalSkipReview,
                propinaYaElegidaCents = propinaYaElegidaCents,  // 🪑 D9
                cobroDeMesa = cobroDeMesa,
                skipLocalOrderValidation = skipLocalOrderValidation,  // 📱 SERIALIZED SALE: Order exists only on backend
                isPortabilidad = isPortabilidad,  // 📱 PORTABILIDAD: 1 vs 2 proof-of-sale photos
                serialNumber = serialNumber,  // 📱 ICCID/serial for receipt
                categoryName = categoryName,  // 📱 Category name for receipt
                // ⭐ Split payment params
                splitType = splitType,
                equalPartsPartySize = equalPartsPartySize,
                equalPartsPayedFor = equalPartsPayedFor,
                paidProductIds = paidProductIds,
                // 💸 REFUND MODE PARAMS
                isRefundMode = isRefundMode,
                refundAmount = refundAmount,
                refundReason = refundReason,
                originalPaymentId = originalPaymentId,
                originalOrderId = originalOrderId,
                originalTotalAmount = originalTotalAmount,
                originalTipAmount = originalTipAmount,
                refundMerchantAccountId = refundMerchantAccountId,
                refundBlumonSerialNumber = refundBlumonSerialNumber,
                // 🎫 CRITICAL: Blumon operation number for CancelIcc (from webhook)
                originalOperationNumber = originalOperationNumber,
                // 🏢 CRITICAL: Payment's venueId for refund API call (NOT auth context's venue!)
                refundVenueId = refundVenueId,
                // 💸 Tip-split override propagated from RefundConfirmationScreen
                refundTipCents = refundTipCents,
                originalReferenceNumber = originalReferenceNumber,
                alreadyRefunded = alreadyRefunded,
                // 💳 PAY-LATER CONTEXT PARAMS
                wasPayLaterOrder = wasPayLaterOrder,
                payLaterOrdersCount = payLaterOrdersCount,
                // 📡 SOCKET PAYMENT SOURCE
                paymentSource = paymentSourceStr,
                socketRequestId = socketRequestId,
                socketProcessedByStaffId = socketProcessedByStaffId,
                soloEfectivo = soloEfectivo,  // 💵 D2 «Cobrar sin red»
                ventaLocalJson = argumentosDelCobro.get<String>("ventaLocalJson"),
                newOrderLabel = if (folio != null) "Pedidos por pagar" else if (cameFromCuentas) "Cuentas por cobrar" else null,
                folio = folio,
                // 🥝 KIOSK MODE PARAMS
                isKioskPayment = isKioskPayment,
                onKioskPaymentSuccess = if (isKioskPayment) { displayOrderNumber, receipt, orderItems ->
                    // Clear kiosk payment state and show success screen
                    // NOTE: For kiosk mode, payment is rendered directly in AppNavigation (bypassing NavHost)
                    // This callback is kept for consistency but shouldn't be reached in normal kiosk flow
                    Timber.i("🥝 [KIOSK] Payment success (NavHost) - showing success screen with order: $displayOrderNumber, items: ${orderItems?.size}")
                    kioskPaymentOrderId = null
                    kioskPaymentAmount = null
                    kioskPaymentOrderNumber = null
                    kioskSuccessOrderNumber = displayOrderNumber
                    kioskSuccessReceipt = receipt
                    kioskSuccessOrderItems = orderItems
                } else null,
                onNavigateBack = {
                    // 🔙 Prefer returning to previous screen (order/menu/fast entry). Fallback to Home.
                    val popped = navController.safePopBackStack()
                    if (!popped) {
                        navController.safePopBackStack(NavRoute.Home.route, inclusive = false)
                    }
                },
                onNavigateHome = {
                    val popped = navController.safePopBackStack(NavRoute.Home.route, inclusive = false)
                    if (!popped) {
                        navController.navigate(NavRoute.Home.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                            launchSingleTop = true
                        }
                    }
                },
                onRefundComplete = {
                    // 💸 Refund success: signal Payments to refresh, then return
                    navController.getBackStackEntry(NavRoute.Payments.route)
                        .savedStateHandle["refreshAfterRefund"] = true
                    val popped = navController.safePopBackStack(NavRoute.Payments.route, inclusive = false)
                    if (!popped) {
                        navController.navigate(NavRoute.Payments.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                    }
                },
                onNavigateToShifts = {
                    // 🆕 «Abrir caja» del error «No hay turno abierto». D666: este cobro SALE de la pila (su ViewModel muere y deja de
                    // escribir las banderas del cobro) y, si es de esta terminal, al volver de Turnos se retoma la MISMA venta en una
                    // pantalla nueva (ver irATurnosDesdeElCobro). No se retira nada (D36): la venta no se abandona. Siempre se retoma:
                    // PaymentScreen llama resetPayment() antes, que ya soltó las llaves del intento; la pantalla vieja no guardaba nada más.
                    navController.irATurnosDesdeElCobro(NavRoute.Payment.route, argumentosDelCobro, retomar = true)
                },
                onNavigateToNewOrder = {
                    if (folio != null) {
                        volverALosFolios(navController, vigiaDeFolios, cobrado = true)
                    } else if (cameFromCuentas) {
                        volverALasCuentas(navController)
                    } else if (cameFromTables) {
                        // 🪑 Mesas, Task 8 — the "Nueva Orden" button only shows
                        // here when the card charge paid the FULL remaining
                        // balance (a partial split routes through
                        // onNavigateToOrder's "Continuar pagando" branch below,
                        // never here — see resolveSuccessRouting's
                        // hasRemainingBalance gate in PaymentScreen.kt). Release
                        // the table the same way TableCheckoutViewModel does for
                        // CASH (clearTable — server rejects if something's still
                        // unpaid) and return to the Mesas floor plan, never the
                        // legacy FloorPlan/unified Cart.
                        // 🪑 hz:1450a1e9:D4: en el alcance del ViewModel, no de la composición: si otra pantalla se abre encima a media
                        // espera, la mesa se libera igual y se vuelve al plano al regresar (ver salirDeMesaTrasCobrar). La sesión y su
                        // época se toman AL TOCAR: si el cajero ya abrió otra mesa cuando llega la respuesta, ésa no se borra (Codex r8,
                        // como releaseTable de TableCheckoutViewModel).
                        val sesionDelCobro = tableSession.current()
                        val epocaDelCobro = tableSession.epoch
                        salirDeMesaTrasCobrar(
                            alcance = pagoVm.viewModelScope,
                            entrada = backStackEntry,
                            liberar = {
                                val venueId = secureStorage.getVenueId()
                                // D20: sin sesión, pedirlo sólo daría 401 (y un 401 no se encola). El SERVIDOR libera la mesa
                                // solo al registrar el cobro completo (`releaseTableIfSettled`), también el que va en la cola.
                                if (salidaAlPinPendiente != null) {
                                    Timber.i("🪑 [Mesas] Sesión cerrada: la mesa la libera el servidor al registrar el cobro")
                                } else if (venueId != null && sesionDelCobro != null) {
                                    tablesRepository.clearTable(venueId, sesionDelCobro.tableId, sesionDelCobro.orderId, sesionDelCobro.isProvisional)
                                        .onFailure { Timber.w(it, "⚠️ [Mesas] clearTable no liberó la mesa tras el cobro con tarjeta") }
                                }
                                if (tableSession.epoch == epocaDelCobro) tableSession.clear()
                            },
                            alPlano = {
                                if (salidaAlPinPendiente != null) {
                                    // D20: sin sesión el plano sólo pediría datos con 401: directo al PIN (la salida pendiente lo suelta).
                                    navController.navigate(NavRoute.Login.route) { popUpTo(0) { inclusive = true } }
                                } else {
                                    navController.navigate(NavRoute.Tables.route) {
                                        popUpTo(NavRoute.Home.route) { inclusive = false }
                                    }
                                }
                            },
                        )
                        Timber.d("🪑 [Navigation] Mesas: cobro con tarjeta completo — liberando mesa y volviendo al plano")
                    } else if (cameFromCheckout) {
                        // 🛒 Came from unified Cart → return there with a fresh
                        // CheckoutViewModel (popping past Home creates a new
                        // backstack entry, so the cart starts empty).
                        navController.navigate(NavRoute.Checkout.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                        Timber.d("🛒 [Navigation] Nueva Orden: returning to unified Checkout")
                    } else {
                        // D34 (20-nov): «Órdenes» ya no existe en la terminal. Un cobro de una orden que no vino de Cobrar,
                        // Mesas ni un folio (p. ej. un cobro remoto del POS) regresa al Inicio.
                        navController.popAlInicio()
                        Timber.d("🏠 [Navigation] Nueva Orden: de vuelta al Inicio (Órdenes ya no existe, D34)")
                    }
                },
                onNavigateToSerializedSale = {
                    // 📱 Serialized sale: return to scanner flow, avoid quick order menu
                    runCatching {
                        navController.getBackStackEntry(NavRoute.SerializedSale.route)
                    }.onSuccess { entry ->
                        entry.savedStateHandle["resetSerializedSale"] = true
                    }

                    val popped = navController.safePopBackStack(NavRoute.SerializedSale.route, inclusive = false)
                    if (!popped) {
                        navController.navigate(NavRoute.SerializedSale.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                        runCatching {
                            navController.getBackStackEntry(NavRoute.SerializedSale.route)
                        }.onSuccess { entry ->
                            entry.savedStateHandle["resetSerializedSale"] = true
                        }
                    }
                    Timber.d("📱 [Navigation] Serialized sale: Returned to scanner flow")
                },
                onNavigateToNewFastPayment = {
                    if (cameFromCheckout) {
                        // 🛒 Came from unified Cart → return there with a fresh
                        // CheckoutViewModel.
                        navController.navigate(NavRoute.Checkout.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                        Timber.d("🛒 [Navigation] Nuevo Pago: returning to unified Checkout")
                    } else {
                        // 🔄 Navigate to FastPaymentEntryScreen for new fast payment
                        navController.navigate(NavRoute.FastPaymentEntry.route) {
                            // Pop back to Home but don't include it (keep Home in backstack)
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                        Timber.d("🔄 [Navigation] Fast payment: Navigated to FastPaymentEntryScreen")
                    }
                },
                onClearTableAndReturnToFloorPlan = { clearedTableId ->
                    // 🪑 Square Pattern: Clear table and return to floor plan
                    // This allows table to become AVAILABLE for new customers
                    coroutineScope.launch {
                        val venueId = secureStorage.getVenueId()
                        if (venueId != null) {
                            Timber.i("🧹 [Navigation] Clearing table $clearedTableId")
                            when (val result = tableRepository.clearTable(venueId, clearedTableId)) {
                                is com.jaac.avoqado_tpv.core.domain.models.Result.Success -> {
                                    Timber.i("✅ [Navigation] Table cleared successfully - navigating to floor plan")
                                }
                                is com.jaac.avoqado_tpv.core.domain.models.Result.Error -> {
                                    Timber.e("❌ [Navigation] Failed to clear table: ${result.exception}")
                                }
                            }
                        } else {
                            Timber.e("❌ [Navigation] Cannot clear table - no venueId in session")
                        }

                        // D34 (20-nov): el plano viejo de «Órdenes» ya no existe; se regresa al Inicio pase lo que pase.
                        navController.popAlInicio()
                    }
                },
                onNavigateToOrder = { continueOrderId, continueTableId ->
                    // ⭐ Split Payment: Navigate back to order to continue paying remaining balance.
                    // ALSO fires on the plain back button before any charge (resolveBackNavigation,
                    // PaymentScreen.kt) — same destination either way, the order isn't done.
                    if (folio != null) {
                        // 🧾 Un folio nunca abre «Órdenes» (dejaría imprimir su comanda sin pagar): vuelve a su pantalla, que relee
                        // lo que falta al tocar «Cobrar».
                        volverALosFolios(navController, vigiaDeFolios, cobrado = false)
                    } else if (cameFromCuentas) {
                        volverALasCuentas(navController)
                    } else if (cameFromTables) {
                        // 🪑 Mesas, Task 8 — TableSession already holds the order/table
                        // context (never cleared mid-checkout), so no args needed. A
                        // partial card payment leaves the check open — TableOrderScreen's
                        // own loadCheck() re-fetches the fresh remaining balance.
                        // D9 (encargo 49276c): también quita la cuenta y el «Cobrar mesa» VIEJOS de la pila; si no,
                        // «atrás» caía en el cobro viejo con el saldo de antes de la tarjeta (ver su KDoc).
                        // hz:d9cc7052:D2: si esta pantalla NUNCA intentó cobrar, «atrás» vuelve a «Cobrar mesa» con la propina escrita
                        // (ella relee su saldo al volver al frente); tras un intento, a la cuenta, como siempre.
                        if (cobroDeMesa?.salirSinCobrar() != true) {
                            Timber.i("🪑 [Navigation] Mesas: volviendo a la cuenta de la mesa (orden %s)", continueOrderId)
                            navController.volverALaCuentaDeLaMesa()
                        }
                    } else if (cameFromCheckout) {
                        // D34 (Codex r1 #1 y r2 #1-#2): antes abría la orden en «Órdenes», que ya no existe. Se regresa a un Cobrar
                        // NUEVO y VACÍO, nunca al carrito de esta venta: este camino también lo toma «atrás» DESPUÉS de un cobro
                        // registrado (p. ej. «sin papel» al imprimir), y el carrito lleno invitaba a cobrar la misma venta otra vez.
                        // La orden ya creada queda en el SERVIDOR (cobrada, o abierta si nunca se cobró).
                        Timber.i("🛒 [Navigation] Atrás desde el cobro de Cobrar (orden %s): Cobrar nuevo, vacío", continueOrderId)
                        // D36: si esta pantalla NUNCA intentó cobrar (la bandera del ViewModel, que no se borra con un reset ni un
                        // error), se pide retirar la venta en el SERVIDOR; este camino también lo toman «Continuar pagando» y el «atrás»
                        // tras un cobro, y ahí la bandera ya está encendida. Corre aparte y no frena la navegación; además deciden la
                        // libreta y la cola de esta terminal y, bajo el candado, el SERVIDOR.
                        if (!pagoVm.yaSeIntentoCobrar() && !wasPayLaterOrder) {
                            retiroDeVentaSinCobro.alRegresarSinCobrar(secureStorage.getVenueId(), continueOrderId)
                        }
                        navController.navigate(NavRoute.Checkout.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                    } else {
                        // D34 (20-nov): sin «Órdenes», la orden se sigue cobrando desde donde se abrió; aquí se regresa al Inicio.
                        Timber.i("🏠 [Navigation] Orden $continueOrderId sin pantalla de Órdenes (D34): de vuelta al Inicio")
                        navController.popAlInicio()
                    }
                },
                onNavigateToPayLaterOrders = {
                    // D34 (20-nov): la lista de cuentas por cobrar de «Órdenes» ya no existe; se regresa al Inicio.
                    Timber.i("🏠 [Navigation] Cuentas por cobrar sin pantalla de Órdenes (D34): de vuelta al Inicio")
                    navController.popAlInicio()
                }
            )
        }

        // Settings Screen
        composable(NavRoute.Settings.route) {
            com.jaac.avoqado_tpv.features.settings.presentation.SettingsScreen(
                onBack = { navController.safePopBackStack() },
                onNavigateToShifts = { navController.navigate(NavRoute.Shifts.route) },
                onNavigateToSelfUpdate = { navController.navigate(NavRoute.SelfUpdate.route) }
            )
        }

        // SuperAdmin Screen - Testing and debugging tools
        composable(NavRoute.SuperAdmin.route) {
            // State to track pending test payment
            var pendingTestPayment by remember { mutableStateOf(false) }

            // Navigate to payment when test payment is triggered
            LaunchedEffect(pendingTestPayment) {
                if (pendingTestPayment) {
                    if (!awaitPaxPaymentReady(context, initializationManager, "SuperAdmin test payment")) {
                        pendingTestPayment = false
                        return@LaunchedEffect
                    }
                    // 🧪 Navigate with test amount ($10.00) and skipReview flag
                    navController.currentBackStackEntry?.savedStateHandle?.apply {
                        set("initialAmount", "10.00")
                        set("skipReview", true)  // Skip rating/tip for test payments
                    }
                    navController.navigate(NavRoute.Payment.route)
                    pendingTestPayment = false // Reset after navigation
                }
            }

            com.jaac.avoqado_tpv.core.presentation.screens.SuperAdminScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onTestPayment = {
                    // Trigger test payment of $10.00
                    pendingTestPayment = true
                },
                onOpenProcessorTransactions = { processor ->
                    // Reconciliation tool — opens the SDK-level
                    // transactions browser for the chosen processor.
                    // Only reachable from SuperAdmin (TOTP-gated).
                    navController.navigate(
                        NavRoute.PaymentTransactions.createRoute(processor.name)
                    )
                },
            )
        }

        // Reports Screen - Sales analytics and reporting dashboard
        composable(NavRoute.Reports.route) {
            val reportsViewModel: com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel =
                hiltViewModel()

            com.jaac.avoqado_tpv.features.reports.presentation.ReportsScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onNavigateToProductPerformance = {
                    // TODO: Implement Product Performance screen navigation
                    Timber.d("📊 Product Performance screen not yet implemented")
                },
                onNavigateToPeriodDetail = { period ->
                    // Store period in ViewModel and navigate to detail screen
                    reportsViewModel.setSelectedPeriod(period)
                    navController.navigate(NavRoute.HistoricalPeriodDetail.route)
                }
            )
        }

        // Historical Period Detail Screen - Detailed view of a single period
        composable(NavRoute.HistoricalPeriodDetail.route) { navBackStackEntry ->
            // Get ViewModel from parent nav graph to access selectedPeriod
            // Using navBackStackEntry as key ensures we don't recreate during recomposition
            val parentEntry = remember(navBackStackEntry) {
                navController.getBackStackEntry(NavRoute.Reports.route)
            }
            val reportsViewModel: com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel =
                hiltViewModel(viewModelStoreOwner = parentEntry)

            val selectedPeriod by reportsViewModel.selectedPeriod.collectAsStateWithLifecycle()

            if (selectedPeriod != null) {
                com.jaac.avoqado_tpv.features.reports.presentation.HistoricalPeriodDetailScreen(
                    period = selectedPeriod!!,
                    venueZoneId = reportsViewModel.venueZoneId,
                    onNavigateBack = {
                        reportsViewModel.clearSelectedPeriod()
                        navController.safePopBackStack()
                    }
                )
            } else {
                // If no period selected, navigate back to reports
                LaunchedEffect(Unit) {
                    Timber.w("⚠️ No period selected for detail screen, navigating back")
                    navController.safePopBackStack()
                }
            }
        }

        // Payments Screen - Payment history with pagination and filters
        composable(
            route = NavRoute.Payments.route,
            arguments = NavRoute.Payments.argumentos
        ) { backStackEntry ->
            // Auto-refresh after refund completion
            val refreshAfterRefund = backStackEntry.savedStateHandle
                .get<Boolean>("refreshAfterRefund") == true
            // Optional deep-link: open detail bottom sheet for this payment
            // as soon as the list finishes loading (used from AngelPay
            // success → "Ver en Pagos").
            val autoOpenPaymentId = backStackEntry.arguments
                ?.getString("autoOpenPaymentId")
                ?.takeIf { it.isNotBlank() }
            // D20 (founder, 17-nov: «lista»): lo que el aviso verde ya no nombra a los 10 min se declara aquí, con la misma declaración.
            val declaracionPorRevisar = remember { kioskEntryPoint.declaracionDesdeElAviso() }
            val venuePorRevisar = remember { secureStorage.getVenueId() }
            com.jaac.avoqado_tpv.features.payments.presentation.PaymentsScreen(
                encabezado = {
                    if (!venuePorRevisar.isNullOrBlank()) {
                        com.jaac.avoqado_tpv.features.payment.presentation.CobrosPorRevisar(venuePorRevisar, declaracionPorRevisar)
                    }
                },
                refreshAfterRefund = refreshAfterRefund,
                onRefundRefreshConsumed = {
                    backStackEntry.savedStateHandle.remove<Boolean>("refreshAfterRefund")
                },
                autoOpenPaymentId = autoOpenPaymentId,
                autoOpenSolicitud = backStackEntry.arguments?.getString("solicitud"),
                autoOpenImporte = ImportePedido.deLaRuta(backStackEntry.arguments),
                sigueAlFrente = { navController.currentBackStackEntry?.id == backStackEntry.id },
                onRespuestaALaCaja = { solicitud, motivo, abrioCon ->
                    if (motivo == null) socketManager.emitTerminalRefundResult(solicitud, "opened", amountCents = abrioCon)
                    else socketManager.emitTerminalRefundResult(solicitud, "rejected", motivo)
                },
                onBack = {
                    navController.safePopBackStack()
                },
                onNavigateToRefund = { payment: Payment, pedido ->
                    // Store payment data in savedStateHandle for RefundConfirmationScreen
                    navController.currentBackStackEntry?.savedStateHandle?.apply {
                        set("paymentId", payment.id)
                        set("orderNumber", payment.orderNumber)
                        // 💸 CRITICAL FIX: Use totalAmount (includes tip), NOT amount (base only)
                        // Blumon rejects refunds where amount doesn't match original payment total
                        set("originalAmount", payment.totalAmount.toString())
                        set("originalTipAmount", payment.tipAmount.toString())
                        set("paymentMethod", payment.method.label) // Payment uses 'method: PaymentMethod' enum
                        set("createdAt", payment.createdAt.toString())
                        set("merchantAccountId", payment.merchantAccountId ?: "")
                        set("blumonSerialNumber", payment.blumonSerialNumber ?: "")
                        set("refundedAmount", (payment.refundedAmount ?: java.math.BigDecimal.ZERO).toString())
                        // Also store original orderId for RefundPayment context
                        set("orderId", payment.orderId)
                        // 🎫 CRITICAL: Blumon operation number for CancelIcc refunds (from webhook)
                        // NOTE: This is the small int (e.g., 75656), NOT referenceNumber (12-digit)
                        set("blumonOperationNumber", payment.blumonOperationNumber ?: 0)
                        // 🏢 CRITICAL: Pass payment's venueId for refund API call (NOT auth context's venue!)
                        // The refund MUST be recorded to the same venue as the original payment
                        set("paymentVenueId", payment.venueId)
                        // AngelPay transaction reference for post-operations auto-refund.
                        set("referenceNumber", payment.referenceNumber ?: "")
                        ImportePedido.pasar(pedido, this)
                    }
                    navController.navigate(NavRoute.RefundConfirmation.createRoute(payment.id))
                }
            )
        }

        // Refund Confirmation Screen - Review refund before processing
        composable(
            route = NavRoute.RefundConfirmation.route,
            arguments = listOf(navArgument("paymentId") { type = NavType.StringType })
        ) { backStackEntry ->
            val paymentId = backStackEntry.arguments?.getString("paymentId") ?: ""

            // Retrieve payment data from savedStateHandle (stored in PaymentsScreen)
            val previousBackStack = navController.previousBackStackEntry
            val paymentHandle = previousBackStack?.savedStateHandle

            // Parse data from savedStateHandle
            val orderNumber = paymentHandle?.get<String>("orderNumber")
            val originalAmount = paymentHandle?.get<String>("originalAmount")?.toBigDecimalOrNull()
                ?: java.math.BigDecimal.ZERO
            val originalTipAmount = paymentHandle?.get<String>("originalTipAmount")?.toBigDecimalOrNull()
                ?: java.math.BigDecimal.ZERO
            val paymentMethod = paymentHandle?.get<String>("paymentMethod") ?: "Tarjeta"
            val createdAtStr = paymentHandle?.get<String>("createdAt")
            val createdAt = createdAtStr?.let {
                try { Instant.parse(it) } catch (e: Exception) { Instant.now() }
            } ?: Instant.now()
            val merchantAccountId = paymentHandle?.get<String>("merchantAccountId") ?: ""
            val blumonSerialNumber = paymentHandle?.get<String>("blumonSerialNumber") ?: ""
            val refundedAmount = paymentHandle?.get<String>("refundedAmount")?.toBigDecimalOrNull()
                ?: java.math.BigDecimal.ZERO
            val orderId = paymentHandle?.get<String>("orderId")
            // 🎫 CRITICAL: Blumon operation number for CancelIcc (from webhook, NOT SDK referenceNumber!)
            val blumonOperationNumber = paymentHandle?.get<Int>("blumonOperationNumber") ?: 0
            // 🏢 CRITICAL: Payment's venueId for refund API call (NOT auth context's venue!)
            val paymentVenueId = paymentHandle?.get<String>("paymentVenueId") ?: ""
            val refundScope = rememberCoroutineScope()
            var procesando by remember(paymentId) { mutableStateOf(false) }
            val devuelveUnaParte = BuildConfig.ENABLE_PAX_SDK && !initializationManager.lectorDelMotor()

            RefundConfirmationScreen(
                pedidoDeLaCaja = remember(paymentId) { ImportePedido.de(paymentHandle) },
                paymentId = paymentId,
                orderNumber = orderNumber,
                originalAmount = originalAmount,
                originalTipAmount = originalTipAmount,
                paymentMethod = paymentMethod,
                createdAt = createdAt,
                merchantAccountId = merchantAccountId,
                blumonSerialNumber = blumonSerialNumber,
                refundedAmount = refundedAmount,
                isProcessing = procesando,
                // 🛡️ AngelPay SDK refunds are all-or-nothing (it re-uses the ORIGINAL
                // sale amount) — hide the partial option on Nexgo builds.
                // 🧾 Hito 3: el motor propio tampoco: Blumon sólo cancela la venta completa.
                allowPartialRefund = devuelveUnaParte,
                // AngelPay refunds the full original total before the backend records it;
                // only PAX can honor "keep the staff tip" by sending a smaller amount.
                supportsSaleOnlyRefund = devuelveUnaParte,
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onConfirmRefund = { refundAmount, refundReason, tipRefundCents ->
                    // 💸 Navigate to PaymentScreen with refund context
                    // Store refund data for PaymentScreen to process
                    Timber.i("💸 [Refund] Confirming refund: $refundAmount for payment: $paymentId, reason: $refundReason, tipRefundCents: $tipRefundCents")

                    // Nexgo/AngelPay refund flow (no extra transactions screen).
                    if (!BuildConfig.ENABLE_PAX_SDK) {
                        val referenceNumber = paymentHandle?.get<String>("referenceNumber").orEmpty()
                        if (referenceNumber.isBlank()) {
                            Toast.makeText(
                                context,
                                "No se encontró referencia AngelPay para este pago.",
                                Toast.LENGTH_LONG
                            ).show()
                            return@RefundConfirmationScreen
                        }
                        if (procesando) {
                            return@RefundConfirmationScreen
                        }

                        procesando = true
                        refundScope.launch {
                            // 🛡️ A5: FAIL-CLOSED — prove the SDK session belongs to the
                            // merchant that owns this payment BEFORE any money moves.
                            val accountReady = ensureAngelPayRefundAccount(
                                merchantRepository = kioskEntryPoint.merchantRepository(),
                                angelPayAuthRepository = kioskEntryPoint.angelPayAuthRepository(),
                                merchantAccountId = merchantAccountId,
                            )
                            if (accountReady.isFailure) {
                                procesando = false
                                Toast.makeText(
                                    context,
                                    accountReady.exceptionOrNull()?.message
                                        ?: "No se pudo verificar la cuenta AngelPay del pago original. No se reembolsó nada.",
                                    Toast.LENGTH_LONG,
                                ).show()
                                return@launch
                            }

                            // 🛡️ Auditoría de Codex F2: lo que impediría REGISTRAR la devolución se comprueba
                            // ANTES del SDK — después, el dinero ya salió y no hay forma buena de rechazarla.
                            recordAngelPayRefundUseCase.validateBeforeSdk(paymentVenueId, merchantAccountId)?.let { motivo ->
                                procesando = false
                                Toast.makeText(context, "$motivo No se reembolsó nada.", Toast.LENGTH_LONG).show()
                                return@launch
                            }

                            val result = recordAngelPayRefundUseCase.processSdkRefund(
                                paymentReference = referenceNumber,
                                originalPaymentId = paymentId,
                                paymentVenueId = paymentVenueId,
                                createdAt = createdAt,
                                requestedReason = refundReason,
                                appContext = context.applicationContext,
                                // 🛡️ P0 guard: the SDK refunds the FULL original sale;
                                // the use case rejects anything that isn't a full,
                                // first-time refund (partial UI is hidden on Nexgo too).
                                requestedAmount = refundAmount,
                                originalAmount = originalAmount,
                                alreadyRefundedAmount = refundedAmount,
                                originalOrderId = orderId,
                                tipRefundCents = tipRefundCents,
                            )

                            result.fold(
                                onSuccess = { approval ->
                                    val message = approval.message
                                    // SDK refund OK → now record in backend so Pagos
                                    // shows it as "Reembolsado" and reports reflect it.
                                    // Best-effort: failure here does NOT undo the SDK
                                    // refund (customer already got the money back),
                                    // we just toast a warning so the operator knows
                                    // to follow up manually.
                                    val backendResult = recordAngelPayRefundUseCase.recordInBackend(
                                        paymentId = paymentId,
                                        orderId = orderId,
                                        paymentVenueId = paymentVenueId,
                                        merchantAccountId = merchantAccountId,
                                        originalTotalAmount = originalAmount,
                                        refundAmount = refundAmount,
                                        refundReason = refundReason,
                                        sdkReferenceNumber = referenceNumber,
                                        tipRefundCents = tipRefundCents,
                                        refundedAmount = refundedAmount,
                                        idempotencyKey = approval.idempotencyKey,
                                    )
                                    procesando = false

                                    backendResult.fold(
                                        onSuccess = {
                                            Timber.i(
                                                "✅ [AngelPay Refund] SDK + backend recorded successfully for payment=%s",
                                                paymentId,
                                            )
                                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                            // Force Pagos to refresh so the "Reembolsado" badge shows up.
                                            navController.salirDeLaDevolucion(backStackEntry, refrescarPagos = true)
                                        },
                                        onFailure = { backendError ->
                                            Timber.e(
                                                backendError,
                                                "⚠️ [AngelPay Refund] SDK refund OK but backend recording FAILED for payment=%s",
                                                paymentId,
                                            )
                                            // 💸 Fase 1, Task 7: el fallo del registro ya no se pierde — quedó
                                            // encolado con la MISMA llave que viajó al servidor — y el aviso dice
                                            // la verdad: la devolución SÍ se hizo. Nunca «contacta soporte» a secas.
                                            val aviso = when (backendError) {
                                                is com.jaac.avoqado_tpv.features.payment.domain.usecase.RefundQueuedException ->
                                                    if (backendError.permanent) {
                                                        // Sin sync: una fila rechazada no se reproduce, la libera una persona.
                                                        "$message\n⚠️ No se pudo registrar. Motivo: ${com.jaac.avoqado_tpv.features.shift.presentation.motivoDelRechazo(backendError.reason)}. NO vuelvas a reembolsar. Avisa al supervisor con la referencia $referenceNumber."
                                                    } else {
                                                        // 🔔 Sync inmediato (QA Nexgo N86, 7-sep-2026): el cobro encolado ya lo pedía;
                                                        // la devolución esperaba los 15 min del worker aunque el servidor volviera antes.
                                                        runCatching { PaymentSyncScheduler.runNow(context) }
                                                        "$message\nℹ️ Avoqado no pudo registrarla de inmediato: quedó guardada en este equipo y se completará sola. NO vuelvas a reembolsar."
                                                    }
                                                is com.jaac.avoqado_tpv.features.payment.domain.usecase.RefundLostException ->
                                                    "$message\n⚠️ Avoqado no pudo registrarla ni en el servidor ni en este equipo. NO vuelvas a reembolsar. Avisa al supervisor con la referencia $referenceNumber para conciliarla a mano."
                                                else ->
                                                    "$message\n⚠️ Backend no registró el reembolso — contacta soporte."
                                            }
                                            Toast.makeText(context, aviso, Toast.LENGTH_LONG).show()
                                            // Still pop back — the SDK cancellation
                                            // already returned money to the customer.
                                            navController.salirDeLaDevolucion(backStackEntry, refrescarPagos = false)
                                        }
                                    )
                                },
                                onFailure = { error ->
                                    procesando = false
                                    val errorMessage = error.message ?: "No se pudo procesar el reembolso AngelPay"
                                    Toast.makeText(context, errorMessage, Toast.LENGTH_LONG).show()
                                }
                            )
                        }
                        return@RefundConfirmationScreen
                    }

                    if (procesando) return@RefundConfirmationScreen
                    procesando = true
                    refundScope.launch {
                        val listo = awaitPaxPaymentReady(context, initializationManager, "Refund payment")
                        val yaHuboOtro = if (!listo) null else otroReembolsoDelCobro(
                            paymentId, paymentVenueId, refundedAmount, kioskEntryPoint.refundQueueRepository(), kioskEntryPoint.paymentRepository(),
                        )
                        procesando = false
                        if (!listo) return@launch
                        if (yaHuboOtro != null) {
                            Toast.makeText(context, yaHuboOtro, Toast.LENGTH_LONG).show()
                            navController.salirDeLaDevolucion(backStackEntry, refrescarPagos = true)
                            return@launch
                        }
                        // D661 · Ruling 116: mientras se preparaba el sistema de pagos, «Ver» o un cobro del POS pudieron poner otra
                        // pantalla: la devolución sólo abre el cobro si la confirmación sigue arriba.
                        if (navController.currentBackStackEntry !== backStackEntry) return@launch

                        navController.currentBackStackEntry?.savedStateHandle?.apply {
                            // Refund mode flag
                            set("isRefundMode", true)

                            // Refund-specific data
                            set("refundAmount", refundAmount.toString())
                            set("refundReason", refundReason.name)
                            set("originalPaymentId", paymentId)
                            set("originalOrderId", orderId)
                            set("originalTotalAmount", originalAmount.toString())
                            set("originalTipAmount", originalTipAmount.toString())
                            // Explicit tip-split override (null = backend default proportional)
                            set("tipRefundCents", tipRefundCents)
                            set("originalReferenceNumber", paymentHandle?.get<String>("referenceNumber"))
                            set("alreadyRefundedAmount", refundedAmount.toString())

                            // Merchant data (CRITICAL for multi-merchant refunds)
                            set("merchantAccountId", merchantAccountId)
                            set("blumonSerialNumber", blumonSerialNumber)
                            // 🎫 CRITICAL: Blumon operation number for CancelIcc refunds (from webhook)
                            set("blumonOperationNumber", blumonOperationNumber)
                            // 🏢 CRITICAL: Payment's venueId for refund API call (NOT auth context's venue!)
                            // The refund MUST be recorded to the same venue as the original payment
                            set("paymentVenueId", paymentVenueId)
                        }

                        // Navigate to PaymentScreen (will detect refund mode and call startRefund)
                        navController.navigate(NavRoute.Payment.route)
                    }
                }
            )
        }

        // Support Screen - Help and support resources
        composable(NavRoute.Support.route) {
            com.jaac.avoqado_tpv.features.support.presentation.SupportScreen(
                onBack = {
                    navController.safePopBackStack()
                }
            )
        }

        // Messages Screen - Full message inbox with filters and pagination
        composable(NavRoute.Messages.route) {
            com.jaac.avoqado_tpv.features.messaging.presentation.MessagesScreen(
                viewModel = tpvMessageViewModel,
                onBack = {
                    navController.safePopBackStack()
                },
                onMessageClick = { tpvMessageViewModel.selectMessage(it) }
            )
        }

        // Training List Screen - Available training modules
        composable(NavRoute.Trainings.route) {
            com.jaac.avoqado_tpv.features.training.presentation.TrainingsListScreen(
                viewModel = trainingViewModel,
                onBack = {
                    navController.safePopBackStack()
                },
                onTrainingClick = { trainingId ->
                    navController.navigate(NavRoute.TrainingViewer.createRoute(trainingId))
                }
            )
        }

        // 📸 Pending Verifications - Non-blocking proof-of-sale upload
        composable("pending_verifications") {
            com.jaac.avoqado_tpv.features.payment.presentation.PendingVerificationsScreen(
                navController = navController
            )
        }

        // Training Step Viewer - Step-by-step training with media + quiz
        composable(
            NavRoute.TrainingViewer.route,
            arguments = listOf(
                androidx.navigation.navArgument("trainingId") {
                    type = androidx.navigation.NavType.StringType
                }
            )
        ) { backStackEntry ->
            val trainingId = backStackEntry.arguments?.getString("trainingId") ?: return@composable
            com.jaac.avoqado_tpv.features.training.presentation.TrainingStepViewer(
                viewModel = trainingViewModel,
                trainingId = trainingId,
                onBack = {
                    navController.safePopBackStack()
                }
            )
        }

        // Self-Update Screen - Check and install app updates via Blumon SDK
        composable(NavRoute.SelfUpdate.route) {
            if (BuildConfig.ENABLE_PAX_SDK) {
                com.jaac.avoqado_tpv.features.self_update.presentation.SelfUpdateScreen(
                    onNavigateBack = {
                        navController.safePopBackStack()
                    }
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Self-update no disponible en tutorialEmu",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        }

        // Split by Product Screen - Select specific products to pay
        composable(
            route = NavRoute.SplitByProduct.route,
            arguments = listOf(navArgument("orderId") { type = NavType.StringType })
        ) { backStackEntry ->
            val orderId = backStackEntry.arguments?.getString("orderId") ?: ""
            val splitByProductScope = rememberCoroutineScope()

            SplitByProductScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onProceedToPayment = { amount, productIds ->
                    splitByProductScope.launch {
                        if (!awaitPaxPaymentReady(context, initializationManager, "Split by product payment")) {
                            return@launch
                        }
                        // 💳 Read wasPayLaterOrder from previous screen and forward to Payment
                        val wasPayLaterOrder = navController.previousBackStackEntry?.savedStateHandle?.get<Boolean>("wasPayLaterOrder") ?: false

                        // Navigate to PaymentScreen with PERPRODUCT split params
                        navController.currentBackStackEntry?.savedStateHandle?.apply {
                            set("initialAmount", amount.toString())
                            set("orderId", orderId)
                            set("splitType", SplitType.PERPRODUCT.value)
                            set("paidProductIds", productIds)
                            // 💳 Forward pay-later context
                            set("wasPayLaterOrder", wasPayLaterOrder)
                        }
                        navController.navigate(NavRoute.Payment.route)
                        Timber.d("💳 Split PERPRODUCT: ${productIds.size} products, amount=$amount | wasPayLater=$wasPayLaterOrder")
                    }
                }
            )
        }

        // Split by Person Screen - Split order equally among N people
        composable(
            route = NavRoute.SplitByPerson.route,
            arguments = listOf(navArgument("orderId") { type = NavType.StringType })
        ) { backStackEntry ->
            val orderId = backStackEntry.arguments?.getString("orderId") ?: ""
            val splitByPersonScope = rememberCoroutineScope()

            SplitByPersonScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onProceedToPayment = { amount, partySize, payingFor ->
                    splitByPersonScope.launch {
                        if (!awaitPaxPaymentReady(context, initializationManager, "Split by person payment")) {
                            return@launch
                        }
                        // 💳 Read wasPayLaterOrder from previous screen and forward to Payment
                        val wasPayLaterOrder = navController.previousBackStackEntry?.savedStateHandle?.get<Boolean>("wasPayLaterOrder") ?: false

                        // Navigate to PaymentScreen with EQUALPARTS split params
                        navController.currentBackStackEntry?.savedStateHandle?.apply {
                            set("initialAmount", amount.toString())
                            set("orderId", orderId)
                            set("splitType", SplitType.EQUALPARTS.value)
                            set("equalPartsPartySize", partySize)
                            set("equalPartsPayedFor", payingFor)
                            // 💳 Forward pay-later context
                            set("wasPayLaterOrder", wasPayLaterOrder)
                        }
                        navController.navigate(NavRoute.Payment.route)
                        Timber.d("💳 Split EQUALPARTS: $payingFor/$partySize parts, amount=$amount | wasPayLater=$wasPayLaterOrder")
                    }
                }
            )
        }

        // Timeclock Screen - Employee clock in/out and breaks
        composable(
            route = NavRoute.Timeclock.route,
            arguments = listOf(
                navArgument("venueId") { type = NavType.StringType },
                navArgument("pin") { type = NavType.StringType },
                navArgument("fromHome") {
                    type = NavType.BoolType
                    defaultValue = false
                },
                navArgument("autoAction") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) { backStackEntry ->
            val context = LocalContext.current
            val timeclockCoroutineScope = rememberCoroutineScope()
            val fromHome = backStackEntry.arguments?.getBoolean("fromHome") ?: false

            TimeclockScreen(
                onNavigateBack = {
                    if (fromHome) {
                        // Coming from WelcomeScreen — just pop back (session already active)
                        Timber.d("🚪 Timeclock back pressed (fromHome) - Popping back to WelcomeScreen")
                        navController.getBackStackEntry(NavRoute.Home.route)
                            .savedStateHandle["refreshAttendance"] = true
                        navController.safePopBackStack()
                    } else {
                        // Coming from LoginScreen — clear session when going back
                        Timber.d("🚪 Timeclock back pressed - Clearing session")
                        secureStorage.clearSession()
                        navController.safePopBackStack()
                    }
                },
                onNavigateToLogin = {
                    if (fromHome) {
                        // Coming from WelcomeScreen — just pop back
                        Timber.d("🚪 Timeclock → back to WelcomeScreen (fromHome)")
                        navController.getBackStackEntry(NavRoute.Home.route)
                            .savedStateHandle["refreshAttendance"] = true
                        navController.safePopBackStack()
                    } else {
                        // After timeclock action, navigate back to login (session already cleared)
                        navController.navigate(NavRoute.Login.route) {
                            popUpTo(NavRoute.Timeclock.route) { inclusive = true }
                        }
                    }
                },
                onAutoLogin = {
                    if (fromHome) {
                        // Coming from WelcomeScreen — just pop back (user already logged in)
                        Timber.d("🔑 Timeclock done (fromHome) - Popping back to WelcomeScreen")
                        navController.getBackStackEntry(NavRoute.Home.route)
                            .savedStateHandle["refreshAttendance"] = true
                        navController.safePopBackStack()
                    } else {
                        // Automatic login after timeclock action (Done button)
                        // Session already saved during PIN verification, just start workers
                        Timber.d("🔑 Auto-login after timeclock - Starting heartbeat")
                        HeartbeatScheduler.start(context)

                        // Start payment sync worker (offline payment queue)
                        Timber.d("💾 Auto-login after timeclock - Starting payment sync")
                        PaymentSyncScheduler.start(context)

                        // 📒 Libreta shadow sweep (periodic 6h + one-shot catch-up; self-gated by paymentLedgerMode)
                        LedgerSweepScheduler.schedule(context)
                        LedgerSweepScheduler.runOnceNow(context)

                        // 📍 Cambaceo: hourly promoter location ping (self-gated by venue flag + 11-18h window)
                        PromoterLocationScheduler.start(context)

                        // 📦 FIX: Ensure modules are loaded before navigating to Home
                        // Without this, WelcomeScreen shows wrong UI (full instead of simplified)
                        // because the modules StateFlow might be empty when coming from Timeclock
                        timeclockCoroutineScope.launch {
                            Timber.d("📦 Auto-login: Fetching modules before navigating to Home")
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                modulesRepository.fetchAndCache()
                            }

                            // Navigate to home (must be on Main thread)
                            navController.navigate(NavRoute.Home.route) {
                                popUpTo(NavRoute.Timeclock.route) { inclusive = true }
                            }
                        }
                    }
                }
            )
        }

        // 📱 Serialized Sale Screen - Quick sell flow for serialized items (SIMs, etc.)
        composable(NavRoute.SerializedSale.route) { backStackEntry ->
            val shouldReset = backStackEntry.savedStateHandle.get<Boolean>("resetSerializedSale") == true
            val serializedPaymentScope = rememberCoroutineScope()
            // D671: una venta a la vez mientras se prepara el lector, y el cobro sólo se abre si la Venta de SIMs sigue arriba.
            val envio = remember { EnvioDePagoRapido(NavRoute.SerializedSale.route) }
            if (shouldReset) {
                backStackEntry.savedStateHandle.remove<Boolean>("resetSerializedSale")
            }
            SerializedSaleScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onNavigateToPayment = { orderId, orderNumber, orderTotal, isPortabilidad, serialNumber, categoryName ->
                    // 📱 Serialized (SIM) sales skip pre-payment verification on BOTH hardware paths — Blumon does this too (see
                    // `submitAmountDirectToMerchant` in PaymentScreen.kt, driven by `skipReview`). Proof-of-sale photos are
                    // captured AFTER the charge, on the success screen, not here.
                    val lanzado = abrirUnSoloCobro(
                        envio, serializedPaymentScope, navController, getPaymentRoute(), soloEfectivo = false,
                        lectorListo = { awaitPaxPaymentReady(context, initializationManager, "Serialized sale payment") },
                    ) { handle ->
                        escribirArgumentosDeVentaSerializada(handle, orderId, orderNumber, orderTotal, isPortabilidad, serialNumber, categoryName)
                        Timber.d("💳 Serialized sale → payment | order $orderId (#$orderNumber), serial=$serialNumber, portabilidad=$isPortabilidad, nexgo=${isAppToAppPayment()}")
                    }
                    if (!lanzado) avisarQueYaSeAbreUnCobro(context)
                },
                resetOnEnter = shouldReset,
                // D671: se pregunta ANTES de vender la SIM en el servidor (quick-sell): si otra venta espera al lector, no se vende.
                puedeCobrar = { (!envio.esperando).also { if (!it) avisarQueYaSeAbreUnCobro(context) } },
                onNavigateToMisSims = {
                    // Plan §3.3 — deep-link when backend returns SIM_NOT_ACCEPTED
                    navController.navigate(NavRoute.MisSims.route)
                }
            )
        }

        // 📦 Serialized Inventory Register Screen - Batch registration of items
        composable(NavRoute.SerializedInventoryRegister.route) {
            SerializedInventoryScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                }
            )
        }

        // 📊 My Sales Screen - Promoter's serialized item sales history
        composable(NavRoute.MySales.route) {
            MySalesScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                },
                onNavigateToCorrection = { verificationId ->
                    navController.navigate(NavRoute.SaleCorrection.createRoute(verificationId))
                }
            )
        }

        // 💰 My Commissions Screen - Promoter's cash-out balance + same-day withdrawal
        composable(NavRoute.MyCommissions.route) {
            com.jaac.avoqado_tpv.features.cash_out.presentation.MyCommissionsScreen(
                onNavigateBack = { navController.safePopBackStack() }
            )
        }

        // 🛠️ Sale Correction Screen - Re-upload rejected documentation (Mis Ventas → Revisar)
        composable(
            route = NavRoute.SaleCorrection.route,
            arguments = listOf(navArgument("verificationId") { type = NavType.StringType }),
        ) {
            com.jaac.avoqado_tpv.features.payment.presentation.SaleCorrectionScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                }
            )
        }

        // 📱 Mis SIMs — promoter's SIM custody inbox (PlayTelecom chain-of-custody, plan §3)
        composable(NavRoute.MisSims.route) {
            com.jaac.avoqado_tpv.features.sim_custody.presentation.MisSimsScreen(
                onBack = { navController.safePopBackStack() },
                onNavigateToCorrection = { verificationId ->
                    // SOLD SIM with rejected documentation → reuse the sale-correction flow
                    navController.navigate(NavRoute.SaleCorrection.createRoute(verificationId))
                },
            )
        }

        // 🥝 KIOSK SUCCESS SCREEN (accessible from staff navigation after kiosk payment)
        // This route is also in KioskNavigation, but we need it here for payment flow
        composable(
            route = NavRoute.KioskSuccess.route,
            arguments = listOf(
                navArgument("orderNumber") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val displayOrderNumber = backStackEntry.arguments?.getString("orderNumber") ?: ""

            com.jaac.avoqado_tpv.features.kiosk.presentation.screens.KioskSuccessScreen(
                orderNumber = displayOrderNumber,
                onTimeout = {
                    // Clear cart and navigate to KioskWelcome
                    Timber.i("🥝 [KIOSK] Success timeout - returning to welcome")
                    navController.navigate(NavRoute.KioskWelcome.route) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        // 🥝 KIOSK WELCOME SCREEN (for kiosk mode reset after success)
        composable(NavRoute.KioskWelcome.route) {
            // When we reach here, kiosk mode should be active, so show the kiosk welcome
            com.jaac.avoqado_tpv.features.kiosk.presentation.screens.KioskWelcomeScreen(
                onStart = {
                    navController.navigate(NavRoute.KioskMenu.route)
                },
                onExitKiosk = {
                    kioskModeManager.exitKioskMode()
                    navController.navigate(NavRoute.Home.route) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        // 🔶 ANGELPAY Payment Screen — SDK embebido con fallback app-to-app en Nexgo
        // COMPLETELY ISOLATED from Blumon PaymentScreen (separate ViewModel, state, route)
        composable(NavRoute.AngelPayPayment.route) { backStackEntry ->
            // 🔴 D.7 (2026-09-11): mismos argumentos congelados que el riel Blumon (ver allá el
            // porqué). El lanzador se captura UNA vez: es a quien le pertenecían estos argumentos.
            val lanzadorDelCobro = remember(backStackEntry) { navController.previousBackStackEntry?.savedStateHandle }
            val argumentosDelCobro = remember(backStackEntry) {
                congelarArgumentosDeCobro(propio = backStackEntry.savedStateHandle, lanzador = lanzadorDelCobro)
            }
            val initialAmount = argumentosDelCobro.get<String>("initialAmount")
            val orderId = argumentosDelCobro.get<String>("orderId")
            val orderNumber = argumentosDelCobro.get<String>("orderNumber")
            // ENTRY POINT — matches Blumon PaymentScreen pattern. When Cobrar
            // (unified Checkout) drove us here, the "Nuevo Cobro" success
            // button must return to a fresh CheckoutScreen, not pop to the
            // legacy FastPaymentEntry/MenuScreen.
            val entryPoint = argumentosDelCobro.get<String>("entryPoint")
            val cameFromCheckout = entryPoint == "checkout"
            // 🪑 Mesas (Plan C, Task 8) — see the Blumon Payment composable above
            // for the full rationale. Nexgo/AngelPay has NO split-payment params
            // (no splitType/equalParts/paidProductIds) and NO "Continuar pagando"
            // callback — TableCheckoutScreen only offers FULLPAYMENT for card on
            // this flavor (verified against AngelPayPaymentScreen's param list,
            // not assumed), so a card charge here is always the whole remaining
            // balance and "start new payment" always means "release the table".
            val cameFromTables = entryPoint == "tables"
            val cameFromCuentas = entryPoint == ENTRADA_CUENTAS  // hz:0e9fdf20:D11: al terminar se vuelve a su lista, que se relee
            val angelPayContext = LocalContext.current

            // 📸 Serialized inventory (SIM) sale — set by SerializedSaleScreen's
            // onNavigateToPayment. Null/false for a normal AngelPay charge.
            val serialNumber = argumentosDelCobro.get<String>("serialNumber")
            val isPortabilidad = argumentosDelCobro.get<Boolean>("isPortabilidad") ?: false
            val skipReview = argumentosDelCobro.get<Boolean>("skipReview") ?: false
            val externalTipCents = argumentosDelCobro.get<Long>("externalTipCents")
            val externalRating = argumentosDelCobro.get<Int>("externalRating")
            // 🪑 D9: la propina que el mesero escribió en Mesas (sólo la pone TableCheckout).
            val propinaYaElegidaCents = argumentosDelCobro.get<Long>(CLAVE_PROPINA_YA_ELEGIDA)
            val externalSkipReview = argumentosDelCobro.get<Boolean>("externalSkipReview") ?: false
            val paymentArgsHandle = lanzadorDelCobro

            // 📡 POS→TPV terminal arbitration: a socket-initiated charge (the socket handler routes
            // to BOTH the Blumon Payment route and this AngelPay route) stashes these keys. The
            // Blumon PaymentScreen already reads them; wire the AngelPay screen the same way so a
            // socket-sourced Nexgo charge reports its result back to the caller (POS long-poll).
            val paymentSource = argumentosDelCobro.get<String>("paymentSource")
            val socketRequestId = argumentosDelCobro.get<String>("socketRequestId")
            // 💵 D2 «Cobrar sin red»: el cobro llegó sin red desde Cobrar ⇒ sólo efectivo.
            val soloEfectivo = argumentosDelCobro.get<Boolean>("soloEfectivo") ?: false
            // 🧾 Tienda híbrida: el cobro de un folio (siempre por TODO lo que falta: Nexgo no cobra en partes).
            val folio = argumentosDelCobro.get<ComandaDeFolio>("folio")

            // D36: el MISMO ViewModel que usaría la pantalla (el de esta entrada): la navegación lee si alguna vez intentó cobrar.
            val angelVm: com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayPaymentViewModel = hiltViewModel()
            val cobroDeMesa = rememberCobroDeMesa(navController, backStackEntry, angelVm::yaSeIntentoCobrar)  // 🪑 hz:d9cc7052:D2
            com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayPaymentScreen(
                viewModel = angelVm,
                // D36 (Codex r2 #7): sólo en una venta de Cobrar el atrás del sistema pasa por la misma salida que la flecha.
                // hz:d9cc7052:D2: y en una mesa: por ahí vuelve la propina escrita y se suelta «Preparando la tarjeta…».
                atrasDelSistemaComoLaFlecha = (cameFromCheckout || cameFromTables) && folio == null,
                initialAmount = initialAmount,
                orderId = orderId,
                orderNumber = orderNumber,
                serialNumber = serialNumber,
                isPortabilidad = isPortabilidad,
                skipReview = skipReview,
                externalTipCents = externalTipCents,
                externalRating = externalRating,
                externalSkipReview = externalSkipReview,
                propinaYaElegidaCents = propinaYaElegidaCents,  // 🪑 D9
                cobroDeMesa = cobroDeMesa,
                paymentSource = paymentSource,
                socketRequestId = socketRequestId,
                soloEfectivo = soloEfectivo,
                ventaLocalJson = argumentosDelCobro.get<String>("ventaLocalJson"),
                folio = folio,
                onNavigateBack = {
                    paymentArgsHandle?.let(::clearPaymentArgs)
                    // D36: «atrás» desde el cobro de una venta de Cobrar (Nexgo): si esta pantalla NUNCA intentó cobrar (la bandera del
                    // ViewModel), se retira en el SERVIDOR. Esta salida también la toman el error, el cancelado y el «sin confirmar»: ahí la
                    // bandera ya está encendida. El carrito sigue en Cobrar; si la cajera vuelve a cobrar, nace otra venta.
                    if (cameFromCheckout && folio == null && !angelVm.yaSeIntentoCobrar()) {
                        retiroDeVentaSinCobro.alRegresarSinCobrar(secureStorage.getVenueId(), orderId)
                    }
                    if (folio != null) {
                        volverALosFolios(navController, vigiaDeFolios, cobrado = false)
                    } else if (cameFromCuentas) {
                        volverALasCuentas(navController)
                    } else if (cobroDeMesa?.salirSinCobrar() != true) {
                        val popped = navController.safePopBackStack()
                        if (!popped) {
                            navController.safePopBackStack(NavRoute.Home.route, inclusive = false)
                        }
                    }
                },
                onNavigateHome = {
                    paymentArgsHandle?.let(::clearPaymentArgs)
                    val popped = navController.safePopBackStack(NavRoute.Home.route, inclusive = false)
                    if (!popped) {
                        navController.navigate(NavRoute.Home.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                            launchSingleTop = true
                        }
                    }
                },
                onViewInPayments = { paymentId ->
                    paymentArgsHandle?.let(::clearPaymentArgs)
                    // Deep-link: open Pagos with this payment's detail
                    // bottom sheet auto-opened. Pops to Home first so the
                    // backstack stays shallow (otherwise: Cobrar →
                    // Success → Pagos → back-back-back to Cobrar).
                    navController.navigate(
                        NavRoute.Payments.createRoute(autoOpenPaymentId = paymentId)
                    ) {
                        popUpTo(NavRoute.Home.route) { inclusive = false }
                    }
                },
                onNavigateToShifts = {
                    paymentArgsHandle?.let(::clearPaymentArgs)
                    // D666: igual que el riel Blumon. Este cobro SALE de la pila y, si es de esta terminal, al volver de Turnos se retoma la
                    // MISMA venta en una pantalla nueva (ver irATurnosDesdeElCobro). No se retira nada (D36). Sólo se retoma si esta
                    // pantalla nunca intentó cobrar (el aviso salió al entrar): tras un intento guarda la llave del QR de cripto, que una
                    // pantalla nueva no tendría (Codex r2 #1); entonces se regresa a donde se lanzó, como «Regresar».
                    navController.irATurnosDesdeElCobro(NavRoute.AngelPayPayment.route, argumentosDelCobro, retomar = !angelVm.yaSeIntentoCobrar())
                },
                onStartNewPaymentOverride = if (folio != null) {
                    {
                        paymentArgsHandle?.let(::clearPaymentArgs)
                        volverALosFolios(navController, vigiaDeFolios, cobrado = true)
                    }
                } else if (cameFromCuentas) {
                    {
                        paymentArgsHandle?.let(::clearPaymentArgs)
                        volverALasCuentas(navController)
                    }
                } else if (cameFromTables) {
                    {
                        paymentArgsHandle?.let(::clearPaymentArgs)
                        // 🪑 Mesas, Task 8 — always the full-remaining case on this
                        // flavor (see the cameFromTables KDoc above: Nexgo has no
                        // split params, so a card charge here is always the whole
                        // balance). Same clearTable-then-navigate-to-Tables as the
                        // Blumon Payment branch above.
                        // 🪑 hz:1450a1e9:D4: en el alcance del ViewModel, no de la composición (ver salirDeMesaTrasCobrar). La sesión y
                        // su época se toman AL TOCAR: otra mesa abierta mientras tanto no se borra (Codex r8).
                        val entry = EntryPointAccessors.fromApplication(
                            angelPayContext.applicationContext,
                            AppNavigationEntryPoint::class.java,
                        )
                        val tablesRepository = entry.tablesRepository()
                        val tableSession = entry.tableSession()
                        val sesionDelCobro = tableSession.current()
                        val epocaDelCobro = tableSession.epoch
                        salirDeMesaTrasCobrar(
                            alcance = angelVm.viewModelScope,
                            entrada = backStackEntry,
                            liberar = {
                                val venueId = secureStorage.getVenueId()
                                if (venueId != null && sesionDelCobro != null) {
                                    tablesRepository.clearTable(venueId, sesionDelCobro.tableId, sesionDelCobro.orderId, sesionDelCobro.isProvisional)
                                        .onFailure { Timber.w(it, "⚠️ [Mesas] clearTable no liberó la mesa tras el cobro AngelPay") }
                                }
                                if (tableSession.epoch == epocaDelCobro) tableSession.clear()
                            },
                            alPlano = {
                                navController.navigate(NavRoute.Tables.route) {
                                    popUpTo(NavRoute.Home.route) { inclusive = false }
                                }
                            },
                        )
                        Timber.d("🪑 [AngelPay] Mesas: cobro con tarjeta completo — liberando mesa y volviendo al plano")
                    }
                } else if (cameFromCheckout) {
                    {
                        paymentArgsHandle?.let(::clearPaymentArgs)
                        // 🛒 Return to unified Cobrar with a fresh CheckoutViewModel.
                        // popUpTo(Home, inclusive=false) + navigate(Checkout) gives
                        // us a brand new backstack entry → fresh VM → empty cart,
                        // matching the Blumon PaymentScreen Cobrar path.
                        navController.navigate(NavRoute.Checkout.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                        Timber.d("🛒 [AngelPay] Nuevo Pago: returning to unified Checkout")
                    }
                } else {
                    {
                        paymentArgsHandle?.let(::clearPaymentArgs)
                        // 🔄 Cobro rapido: pantalla NUEVA de captura de monto, igual que el
                        // riel Blumon (onNavigateToNewFastPayment mas arriba en este archivo).
                        // Antes este caso quedaba en null y el boton caia al onNavigateBack()
                        // del AngelPayPaymentScreen: un pop que regresaba a donde fuera que
                        // vinieras, no a un cobro nuevo. Por eso no se sentia como "Nuevo Pago".
                        navController.navigate(NavRoute.FastPaymentEntry.route) {
                            popUpTo(NavRoute.Home.route) { inclusive = false }
                        }
                        Timber.d("🔄 [AngelPay] Nuevo Pago: a FastPaymentEntryScreen")
                    }
                },
                // La etiqueta tiene que decir a donde te lleva, igual que
                // `resolveSuccessRouting` en el riel Blumon. Con "Nuevo Pago" fijo, cobrar una
                // mesa decia eso y te mandaba al PLANO DE MESAS. ("Nueva Venta" del caso
                // serializado la resuelve la pantalla, que es quien conoce isSerializedFlow;
                // el carrito se queda en "Nuevo Pago", igual que Blumon.)
                newPaymentLabel = if (folio != null) "Pedidos por pagar" else if (cameFromCuentas) "Cuentas por cobrar" else if (cameFromTables) "Nueva venta" else "Nuevo Pago",
            )
        }

        composable(
            route = NavRoute.PaymentTransactions.route,
            arguments = listOf(
                navArgument("processorType") { type = NavType.StringType },
            )
        ) {
            com.jaac.avoqado_tpv.features.payment.presentation.transactions.PaymentTransactionsScreen(
                onNavigateBack = {
                    navController.safePopBackStack()
                }
            )
        }
    }

            // 🔄 SESSION EXPIRING OVERLAY
            // Shows loading overlay when session is being verified/refreshed
            // Prevents jarring transition from current screen to Login
            if (isSessionExpiring) {
                SessionExpiringOverlay()
            }

            // 📥 UPDATE REQUEST DIALOG (Remote update command from dashboard)
            // Shows dialog when dashboard sends REQUEST_UPDATE command
            // User can accept (download + install) or dismiss
            if (BuildConfig.ENABLE_PAX_SDK && updateRequestManager != null && updateRequestState !is UpdateRequestState.Idle) {
                UpdateRequestDialog(
                    state = updateRequestState,
                    onAccept = {
                        Timber.i("📥 [AppNavigation] User accepted update request")
                        updateCoroutineScope.launch {
                            updateRequestManager.acceptUpdate()
                        }
                    },
                    onDismiss = {
                        Timber.i("📥 [AppNavigation] User dismissed update request")
                        updateRequestManager.resetState()
                    },
                    onRetry = {
                        Timber.i("📥 [AppNavigation] User retrying update")
                        updateCoroutineScope.launch {
                            updateRequestManager.acceptUpdate()
                        }
                    }
                )
            }

            // 📨 TPV MESSAGE DIALOG (Dashboard → Terminal messaging)
            // Shows announcements, surveys, and action messages from dashboard
            tpvMessageState.currentMessage?.let { message ->
                TpvMessageDialog(
                    message = message,
                    selectedSurveyOptions = tpvMessageState.selectedSurveyOptions,
                    isSubmitting = tpvMessageState.isSubmitting,
                    onAcknowledge = { tpvMessageViewModel.acknowledgeMessage() },
                    onDismiss = { tpvMessageViewModel.dismissMessage() },
                    onToggleSurveyOption = { tpvMessageViewModel.toggleSurveyOption(it) },
                    onSubmitSurvey = { tpvMessageViewModel.submitSurveyResponse() },
                    onExecuteAction = { tpvMessageViewModel.executeAction() }
                )
            }
        }  // Close Box
    }  // Close Column

    // 🔒 FORCE UPDATE DIALOG (Global overlay - shown AFTER navigation content)
    // Dialog overlays on top of everything, blocking interaction until update
    // Placed here so navController has all routes available
    // Don't show on SelfUpdate screen (user is already updating)
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    val isOnSelfUpdateScreen = currentRoute == NavRoute.SelfUpdate.route

    if (BuildConfig.ENABLE_PAX_SDK && forceUpdateAlert != null && !isOnSelfUpdateScreen) {
        Timber.i("🔒 [ForceUpdate] Showing force update dialog for ${forceUpdateAlert.versionName}")
        com.jaac.avoqado_tpv.core.presentation.components.ForceUpdateDialog(
            update = forceUpdateAlert,
            onUpdate = {
                Timber.i("🔒 [ForceUpdate] User clicked update - navigating to SelfUpdate")
                // If in kiosk mode, exit first then navigate
                if (isKioskMode) {
                    kioskModeManager.exitKioskMode()
                }
                navController.navigate(NavRoute.SelfUpdate.route)
            }
        )
    }
}

/**
 * Splash Screen
 *
 * Initial screen that determines navigation flow based on:
 * 1. Activation status (via SecureStorage)
 * 2. Authentication status (via session token)
 *
 * Displays Avoqado logo with loading indicator while checking.
 *
 * Pattern: Square POS / Toast POS - Simple logo + loading, no buttons or complex UI
 */
@Composable
private fun SplashScreen(
    deviceInfoManager: DeviceInfoManager,
    secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
    modulesRepository: com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository,
    apiDelArranque: com.jaac.avoqado_tpv.core.data.network.ApiDelArranque,
    onNavigateToActivation: () -> Unit,
    onNavigateToLogin: () -> Unit,
    onNavigateToHome: () -> Unit
) {
    LaunchedEffect(Unit) {
        // ✅ Square/Toast Pattern: Check activation status with BACKEND first
        // This prevents routing to LoginScreen when terminal has venueId locally
        // but activatedAt = NULL on backend (happens after DB reset)

        // 🚀 Optimization: Run network call on IO thread to prevent freezing Splash animation
        // Previously caused ~2.6s UI freeze (160 skipped frames)
        val backendStatusResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            // 🚀 Encargo 097e01: con tope corto y fila propia (ApiDelArranque): con el SERVIDOR mudo falla en ~3 s y sigue el
            // camino «sin red» de abajo, en vez de esperar 25 s (62 s medidos en la PAX con las dos preguntas).
            deviceInfoManager.checkActivationStatusWithBackend { serial, environment ->
                apiDelArranque.checkActivationStatus(serial, environment)
            }
        }

        when (backendStatusResult) {
            is com.jaac.avoqado_tpv.core.domain.models.Result.Success -> {
                val status = backendStatusResult.data

                // hz:4c6cc82a:D18: si la activaron en otra sucursal mientras estaba apagada, «Activar Terminal» la pasa a ella. Seguir abriría el
                // Inicio con la sesión de la anterior y las cuentas de cobro de la nueva.
                if (!status.isActivated || deviceInfoManager.activadaEnOtraSucursal(status)) {
                    // Backend says not activated → force re-activation
                    Timber.w("🔐 Backend reports not activated, or activated in another venue - navigating to activation")
                    onNavigateToActivation()
                } else {
                    // ✅ Backend confirms activation → fetch modules BEFORE navigating
                    Timber.d("✅ Backend confirms activation - fetching modules")
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        modulesRepository.fetchAndCache { venueId -> apiDelArranque.getModules(venueId) }
                    }

                    // Now check session and navigate
                    val hasValidSession = secureStorage.abreEnInicio()
                    if (hasValidSession) {
                        Timber.d("🔑 Valid session found - navigating to Home")
                        onNavigateToHome()
                    } else {
                        Timber.d("🔐 No valid session - navigating to Login")
                        onNavigateToLogin()
                    }
                }
            }
            is com.jaac.avoqado_tpv.core.domain.models.Result.Error -> {
                // Network error → trust local venueId (offline support)
                Timber.w(backendStatusResult.exception, "⚠️ Network error checking backend - using local venueId")

                val localActivated = deviceInfoManager.isDeviceActivated()
                if (!localActivated) {
                    Timber.d("🔐 No local venueId - navigating to activation")
                    onNavigateToActivation()
                } else {
                    // Trust local venueId when offline - try to fetch modules anyway
                    Timber.d("📱 Offline mode - trusting local venueId, trying to fetch modules")
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        modulesRepository.fetchAndCache { venueId -> apiDelArranque.getModules(venueId) }
                    }

                    val hasValidSession = secureStorage.abreEnInicio()
                    if (hasValidSession) {
                        Timber.d("🔑 Valid session found - navigating to Home")
                        onNavigateToHome()
                    } else {
                        Timber.d("🔐 No valid session - navigating to Login")
                        onNavigateToLogin()
                    }
                }
            }
        }
    }

    // ✅ TRUE Splash Screen - Only logo + loading (Square/Toast pattern)
    SplashScreenContent()
}

/**
 * Splash Screen Content
 *
 * Signature splash screen with Avoqado branding.
 * Displayed while checking activation and authentication status.
 *
 * The native Android splash presents the seed first; this Compose screen
 * continues the same visual by growing the green silhouette from its tail.
 */
@Composable
private fun SplashScreenContent() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            AvoqadoBrandLoader(size = 156.dp)
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.splash_title),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        // Version text at the bottom
        Text(
            text = "v${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp)
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun SplashScreenContentPreview() {
    AvoqadoTheme {
        SplashScreenContent()
    }
}

/**
 * Session Expiring Overlay
 *
 * Full-screen overlay shown when session is being verified/refreshed.
 * This provides visual feedback during the 401 → refresh → login flow.
 *
 * **Design:**
 * - Semi-transparent dark background (blocks user interaction)
 * - Card with loading indicator and message
 * - Message: "Verificando sesión..." (user-friendly)
 *
 * **UX Improvement:**
 * Before: User sees abrupt transition from any screen to Login
 * After: User sees "Verificando sesión..." → Login screen appears
 */
@Composable
private fun SessionExpiringOverlay() {
    // hz:0bf412ef:D1: sin esto los toques pasaban al «Cobrar» o «Cambiar usuario» de abajo.
    AvoqadoLoadingOverlay(message = stringResource(R.string.session_verifying), modifier = Modifier.consumirToques())
}


private fun clearPaymentArgs(handle: SavedStateHandle) {
    handle.remove<String>("orderId")
    handle.remove<String>("orderNumber")
    handle.remove<String>("tableId")
    handle.remove<Boolean>("skipLocalOrderValidation")

    handle.remove<String>("splitType")
    handle.remove<Int>("equalPartsPartySize")
    handle.remove<Int>("equalPartsPayedFor")
    handle.remove<List<String>>("paidProductIds")

    handle.remove<Boolean>("isRefundMode")
    handle.remove<String>("refundAmount")
    handle.remove<String>("refundReason")
    handle.remove<String>("originalPaymentId")
    handle.remove<String>("originalOrderId")
    handle.remove<String>("originalTotalAmount")
    handle.remove<String>("originalTipAmount")
    handle.remove<String>("merchantAccountId")
    handle.remove<String>("blumonSerialNumber")
    handle.remove<Int>("blumonOperationNumber")
    handle.remove<String>("paymentVenueId")
    handle.remove<String>("originalReferenceNumber")
    handle.remove<String>("alreadyRefundedAmount")

    handle.remove<Boolean>("wasPayLaterOrder")
    handle.remove<Int>("payLaterOrdersCount")
    handle.remove<Boolean>("isKioskPayment")

    handle.remove<Long>("externalTipCents")
    handle.remove<Int>("externalRating")
    handle.remove<Boolean>("externalSkipReview")
    handle.remove<Long>(CLAVE_PROPINA_YA_ELEGIDA)
    handle.remove<String>("paymentSource")
    handle.remove<String>("socketRequestId")
    handle.remove<String>("socketProcessedByStaffId")
    handle.remove<Boolean>("soloEfectivo")
    handle.remove<String>("ventaLocalJson")
    handle.remove<ComandaDeFolio>("folio")

    // 🧹 Critical: also clear inputs read by Payment screen on next manual nav.
    // Without these, a cancelled socket request leaves $50 amount + skipReview=true
    // pegado in Home savedStateHandle → next "Cobro Rápido" inherits stale values.
    handle.remove<String>("initialAmount")
    handle.remove<Boolean>("skipReview")
}

/**
 * Starts a terminal-led payment with a fresh navigation context.
 *
 * A cancelled POS→TPV request leaves its arguments in the previous destination's
 * [SavedStateHandle]. Reusing that handle without clearing it makes the next manual payment
 * inherit `skipReview=true`, the external tip/rating, and the socket request id.
 */
internal fun prepareManualPaymentArgs(handle: SavedStateHandle, amount: String, soloEfectivo: Boolean = false) {
    clearPaymentArgs(handle)
    handle["initialAmount"] = amount
    handle["skipReview"] = false
    // 💵 D7: sólo se escribe si va en sólo efectivo; clearPaymentArgs ya quitó uno viejo.
    if (soloEfectivo) handle["soloEfectivo"] = true
}

/**
 * D667 (21-nov) · TPV · PAGO RÁPIDO: «Cobrar» abre UN cobro por envío.
 *
 * Con la PAX lenta («Preparando sistema de pagos») la pantalla ya está en $0 (Ruling 115) y el cajero vuelve a teclear y a
 * cobrar. Antes arrancaban dos envíos, los dos navegaban, el segundo escribía su importe en la entrada del PRIMER cobro y
 * apilaba otro encima: al salir del segundo con «atrás» quedaba el primero listo para cobrar.
 *  - [lanzar]: mientras un envío espera al sistema de pagos, otro no arranca. Se suelta cuando ese envío termina como sea:
 *    abrió el cobro, el sistema de pagos falló, o la pantalla salió (su scope se cancela). Un envío en sólo efectivo
 *    ([sinEspera]: sin red, D7) no espera al lector y no respeta el candado: si la red se cae mientras otro «Cobrar»
 *    espera, el efectivo abre ya (Codex r1 #1) y deja suelto el candado.
 *  - Cada envío que arranca recibe su turno y sólo el ÚLTIMO puede abrir: el que esperaba al lector cuando arrancó el
 *    efectivo ya no abre nada aunque el cajero regrese a esta pantalla antes de que el lector termine (Codex r2).
 *  - [abrir]: además, sólo si la pantalla que lo pidió ([origen]) sigue arriba. Si no (el cobro ya se abrió y un toque cae
 *    en la animación de salida, el POS abrió su cobro primero), no escribe en la entrada de nadie ni apila otro.
 * Una instancia por pantalla (`remember`), usada sólo en el hilo principal.
 * D671: Cobrar y Venta de SIMs usan la misma pieza ([abrirUnSoloCobro]), con sus propios argumentos.
 */
internal class EnvioDePagoRapido(private val origen: String) {
    private var ultimoTurno = 0
    private var turnoEsperando: Int? = null

    /** D671: un envío espera al lector. Cobrar y SIMs lo preguntan ANTES de crear la orden o vender la SIM en el servidor. */
    val esperando: Boolean get() = turnoEsperando != null

    fun lanzar(sinEspera: Boolean = false, arrancar: (turno: Int) -> kotlinx.coroutines.Job): Boolean {
        if (!sinEspera && turnoEsperando != null) return false
        val turno = ++ultimoTurno
        turnoEsperando = if (sinEspera) null else turno
        arrancar(turno).invokeOnCompletion { if (turnoEsperando == turno) turnoEsperando = null }
        return true
    }

    fun abrir(turno: Int, navController: androidx.navigation.NavController, rutaDelCobro: String, amount: String, soloEfectivo: Boolean): Boolean =
        abrir(turno, navController, rutaDelCobro) { prepareManualPaymentArgs(it, amount, soloEfectivo) }

    /** D671: [escribir] deja los argumentos del cobro en la entrada de [origen], sólo si este turno abre. */
    fun abrir(turno: Int, navController: androidx.navigation.NavController, rutaDelCobro: String, escribir: (SavedStateHandle) -> Unit): Boolean {
        val arriba = navController.currentDestination?.route
        if (turno != ultimoTurno || arriba != origen) {
            Timber.w("💳 [Un cobro] No se abre el cobro del turno $turno (último $ultimoTurno; arriba «$arriba», origen «$origen») (D667/D671)")
            return false
        }
        navController.currentBackStackEntry?.savedStateHandle?.let(escribir)
        navController.navigate(rutaDelCobro)
        return true
    }
}

/**
 * D671 (21-nov) · TPV SOLA · COBRAR y VENTA DE SIMs. El mismo hueco de D667: con el lector preparándose (renovación de las 23 h,
 * reparación, cambio de comercio) cada toque arrancaba su espera y, al estar listo, los dos navegaban; el segundo escribía en la
 * entrada del primer cobro y apilaba otro encima. Ahora pasa por [EnvioDePagoRapido]: un envío a la vez, sólo el último turno
 * abre y sólo si la pantalla de origen sigue arriba. [soloEfectivo] (sin red) no espera al lector ni respeta el candado.
 * [lectorListo] es `awaitPaxPaymentReady`. Devuelve false si se ignoró (quien llama avisa).
 * [alNoAbrirse] corre UNA vez por cada envío que el candado no deja abrir: ignorado mientras otro espera, sustituido por un turno
 * más nuevo, o con otra pantalla arriba (Codex r2 #1 y #2). No corre si el lector falla o se sale de la pantalla: eso lo ve
 * [lectorListo]. Cobrar lo usa para retirar con D36 la orden que ya creó y que nunca tendrá pantalla de cobro.
 */
internal fun abrirUnSoloCobro(
    envio: EnvioDePagoRapido,
    scope: kotlinx.coroutines.CoroutineScope,
    navController: androidx.navigation.NavController,
    rutaDelCobro: String,
    soloEfectivo: Boolean,
    lectorListo: suspend () -> Boolean,
    alNoAbrirse: () -> Unit = {},
    escribir: (SavedStateHandle) -> Unit,
): Boolean {
    val lanzado = envio.lanzar(sinEspera = soloEfectivo) { turno ->
        scope.launch {
            if (!soloEfectivo && !lectorListo()) return@launch
            if (!envio.abrir(turno, navController, rutaDelCobro, escribir)) alNoAbrirse()
        }
    }
    if (!lanzado) alNoAbrirse()
    return lanzado
}

/** Lo que «Cobrar» le deja a la pantalla de cobro (movido tal cual de `onNavigateToPayment`, D671). */
internal fun escribirArgumentosDeCobrar(
    handle: SavedStateHandle,
    payload: com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload,
    soloEfectivo: Boolean,
) {
    handle.set("initialAmount", payload.amountPesosString)
    handle.set("soloEfectivo", soloEfectivo)
    // Tag the source so the Payment success screen knows to route "Nueva Orden" / "Nuevo Pago" back to the unified Cart
    // instead of the legacy FastPaymentEntry or MenuScreen.
    handle.set("entryPoint", "checkout")
    when (payload) {
        is com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.Order -> {
            handle.set("orderId", payload.orderId)
            handle.set("orderNumber", payload.orderNumber)
            handle.set("wasPayLaterOrder", payload.wasPayLaterOrder)
        }
        is com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.Fast -> {
            // Nothing extra — FAST flow uses just initialAmount, matching the existing FastPaymentEntry behavior.
        }
        is com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.CompletedFreeCart -> {
            // Unreachable: CheckoutScreen short-circuits this payload (free cart already closed on the backend; UI shows a
            // snackbar and stays on Checkout instead of navigating). Branch kept exhaustive for the compiler.
        }
        is com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.VentaLocal -> {
            // 💵 «Cobrar» sin red: la venta guardada viaja a la pantalla de cobro (sólo efectivo), que inserta su fila con la MISMA
            // llave antes de tocar la red (C3). Sin orden: la crea el servidor al subirla.
            handle.set("ventaLocalJson", payload.ventaLocalJson)
        }
        is com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload.VentaEnCeroGuardada -> {
            // Unreachable: CheckoutScreen short-circuits this payload (la venta en $0 ya quedó guardada como fila; Cobrar muestra
            // «Venta en $0 guardada» y no abre la pantalla de cobro). Branch kept exhaustive for the compiler.
        }
    }
}

/**
 * Lo que la Venta de SIMs le deja a la pantalla de cobro (movido tal cual de `onNavigateToPayment`, D671).
 * ⚠️ La orden la creó el quick-sell del servidor y no existe en el aparato: `skipLocalOrderValidation`.
 */
internal fun escribirArgumentosDeVentaSerializada(
    handle: SavedStateHandle,
    orderId: String,
    orderNumber: String?,
    orderTotal: String,
    isPortabilidad: Boolean,
    serialNumber: String?,
    categoryName: String?,
) {
    handle.set("initialAmount", orderTotal)
    handle.set("orderId", orderId)
    handle.set("orderNumber", orderNumber)  // 🆕 Pass order number for receipt FOLIO
    handle.set("skipReview", true)  // Skip tip/review for serialized sales
    handle.set("skipLocalOrderValidation", true)  // 🆕 Order exists only on backend
    handle.set("isPortabilidad", isPortabilidad)  // Portabilidad: 1 vs 2 proof-of-sale photos
    handle.set("serialNumber", serialNumber)  // 📱 ICCID/serial for receipt
    handle.set("categoryName", categoryName)  // 📱 Category name for receipt
}

/**
 * Todas las claves que las dos pantallas de cobro (Blumon y AngelPay) leen de quien las lanzó.
 * Una clave que se lea en esas pantallas y no esté aquí llegaría siempre nula: lo vigila
 * `ArgumentosDelCobroSeLeenUnaVezTest`.
 */
/**
 * D9 (12-nov): la propina en centavos que el mesero escribió en «Mesas» (`TableCheckoutScreen`). La pone SÓLO la
 * costura de Mesas; «Cobrar» la cobra sin volver a preguntarla (la calificación sigue igual). Es distinta de
 * `externalTipCents` a propósito: el cobro remoto del POS siempre manda propina (aunque sea 0) y sus reglas no cambian.
 */
internal const val CLAVE_PROPINA_YA_ELEGIDA = "propinaYaElegidaCents"

internal val CLAVES_DE_COBRO: List<String> = listOf(
    "initialAmount", "skipReview", "externalTipCents", "externalRating", "externalSkipReview", CLAVE_PROPINA_YA_ELEGIDA,
    "orderId", "orderNumber", "tableId", "entryPoint", "skipLocalOrderValidation",
    "isPortabilidad", "serialNumber", "categoryName",
    "splitType", "equalPartsPartySize", "equalPartsPayedFor", "paidProductIds",
    "isRefundMode", "refundAmount", "refundReason", "originalPaymentId", "originalOrderId",
    "originalTotalAmount", "originalTipAmount", "merchantAccountId", "blumonSerialNumber",
    "blumonOperationNumber", "paymentVenueId", "tipRefundCents", "originalReferenceNumber", "alreadyRefundedAmount",
    "wasPayLaterOrder", "payLaterOrdersCount", "isKioskPayment",
    "paymentSource", "socketRequestId", "socketProcessedByStaffId",
    "soloEfectivo", "ventaLocalJson", "folio",
)

internal const val CLAVE_ARGUMENTOS_CONGELADOS = "paymentArgsFrozen"

/** hz:0e9fdf20:D11: el `entryPoint` de un cobro que empezó en «Cuentas por cobrar». */
private const val ENTRADA_CUENTAS = "cuentas"

/** Marca en la entrada de «Pedidos por pagar»: el cobro del folio terminó (se vuelve a la lista, no al folio). */
private const val FOLIO_COBRADO = "folioCobrado"

/** Parte 2: el folio releído que abre «Saldo o tarjeta de regalo» (en la entrada de «Pedidos por pagar»). */
private const val APERTURA_DE_SALDO = "aperturaDeSaldo"

/** Parte 2 (2e·3): centavos pagados con saldo; al volver a «Pedidos por pagar» se abre el cobro de siempre por lo que falta. */
private const val COBRAR_RESTO_CON_SALDO = "cobrarRestoConSaldo"

/**
 * El cobro de un folio regresa SIEMPRE a «Pedidos por pagar» (nunca a «Órdenes»/`Menu`) y el vigía pregunta ya, para que el folio
 * cobrado pase a «Por entregar». [cobrado] = terminó: la lista, no el folio.
 */
private fun volverALosFolios(navController: NavHostController, vigia: com.jaac.avoqado_tpv.features.onlineorders.data.VigiaDeFolios, cobrado: Boolean) {
    vigia.sondearYa()
    if (cobrado) {
        runCatching { navController.getBackStackEntry(NavRoute.PorPagar.route) }
            .onSuccess { it.savedStateHandle[FOLIO_COBRADO] = true }
    }
    if (!navController.popBackStack(NavRoute.PorPagar.route, inclusive = false)) navController.safePopBackStack()
}

/** Cobrada o no, se vuelve a «Cuentas por cobrar» (que se relee al verse) o, si ya no está en la pila, al Inicio. */
private fun volverALasCuentas(navController: NavHostController) {
    if (!navController.popBackStack(NavRoute.CuentasPorCobrar.route, inclusive = false)) navController.popAlInicio()
}

/**
 * 🔴 D.7 (2026-09-11) — los argumentos de un cobro son de UN solo uso y los lee UNA sola vez la
 * entrada del propio cobro.
 *
 * La primera vez que se compone una pantalla de cobro, copia sus argumentos del handle de quien
 * la lanzó a SU propia entrada ([propio]) y los BORRA del lanzador, en el mismo paso. Después
 * la pantalla lee sólo de [propio] (sobrevive a una recreación en el mismo proceso; un proceso nuevo ya no restaura
 * esta pantalla, ver `EstadoDelProceso`), y:
 *  - la pantalla que sale ya no puede leer los argumentos de la solicitud remota siguiente,
 *    que el colector escribe en ese mismo handle antes de empujar otra entrada (camino 1);
 *  - salir por CUALQUIER vía —callbacks, atrás del sistema, un pop del colector— deja al lanzador
 *    limpio: el siguiente cobro local no nace remoto ni hereda la propina o la orden de otra
 *    solicitud (camino 2).
 * Idempotente: una segunda llamada sobre la misma entrada no vuelve a copiar nada.
 */
internal fun congelarArgumentosDeCobro(propio: SavedStateHandle, lanzador: SavedStateHandle?): SavedStateHandle {
    if (propio.get<Boolean>(CLAVE_ARGUMENTOS_CONGELADOS) == true) return propio
    if (lanzador != null && lanzador !== propio) {
        CLAVES_DE_COBRO.forEach { clave ->
            if (lanzador.contains(clave)) propio[clave] = lanzador.get<Any?>(clave)
        }
        CLAVES_DE_COBRO.forEach { clave -> lanzador.remove<Any?>(clave) }
    }
    propio[CLAVE_ARGUMENTOS_CONGELADOS] = true
    return propio
}

private fun formatAmountFromCents(amountCents: Long): String {
    return BigDecimal(amountCents)
        .movePointLeft(2)
        .setScale(2, RoundingMode.HALF_UP)
        .toPlainString()
}

/** D667/D671: un segundo «Cobrar» (Pago rápido, Cobrar, Venta de SIMs) mientras el primero se prepara no hace nada, pero se dice. */
private fun avisarQueYaSeAbreUnCobro(context: Context) {
    Timber.w("💳 [Un cobro] «Cobrar» ignorado: ya se está abriendo un cobro (D667/D671)")
    Toast.makeText(context, "Ya se está abriendo un cobro. Espera un momento.", Toast.LENGTH_SHORT).show()
}

private suspend fun awaitPaxPaymentReady(
    context: Context,
    initializationManager: InitializationManager,
    source: String,
    showPreparingToast: Boolean = true,
    /** El aviso si no se pudo preparar; `null` = sin aviso (la pantalla que vuelve ya lo dice). */
    mensajeDeFalla: String? = MENSAJE_SISTEMA_DE_PAGOS_NO_INICIALIZADO,
    /** El cobro que manda la tablet y el kiosco sólo cobran con tarjeta: sin cuentas, se niegan como siempre. */
    tambienSinCuentas: Boolean = false,
): Boolean {
    if (!BuildConfig.ENABLE_PAX_SDK) {
        return true
    }
    if (!tambienSinCuentas) {
        val cuentas = EntryPointAccessors.fromApplication(context.applicationContext, AppNavigationEntryPoint::class.java)
            .merchantRepository().getMerchants().first()
        if (!hayLectorQueEsperar(BuildConfig.ENABLE_PAX_SDK, cuentas)) return true
    }

    if (initializationManager.isInitialized.value) {
        return true
    }

    if (showPreparingToast) {
        Toast.makeText(
            context,
            "Preparando sistema de pagos. Espera un momento.",
            Toast.LENGTH_SHORT
        ).show()
    }

    val result = withContext(Dispatchers.IO) {
        initializationManager.awaitInitialization()
    }

    if (result.isSuccess && initializationManager.isInitialized.value) {
        return true
    }

    Timber.e(
        result.exceptionOrNull(),
        "❌ [$source] Blumon SDK not ready; blocking payment navigation"
    )
    if (mensajeDeFalla != null) Toast.makeText(context, mensajeDeFalla, Toast.LENGTH_LONG).show()
    return false
}

private const val MENSAJE_SISTEMA_DE_PAGOS_NO_INICIALIZADO = "Sistema de pagos no inicializado. Toca Reintentar o reinicia la terminal."

/** hz:80ad6cb1:D2 (Codex c-r8 #1): en la entrada de «Cobrar mesa», `true` = «Cobrar» se cerró sin mostrar «Método de Pago». */
internal const val CLAVE_TARJETA_NO_ABRIO = "tarjetaDeMesaNoAbrio"

/** hz:9a3fa1e1:D4: «Enviar ronda» se tocó en el menú de Mesas; «Ver cuenta» la manda. */
internal const val CLAVE_ENVIAR_RONDA = "enviarRondaDeMesa"

/** hz:80ad6cb1:D2 (Codex c-r9 #4): en la entrada de «Cobrar», `true` = su «Método de Pago» ya se mostró (sobrevive a recrear la pantalla). */
internal const val CLAVE_PANTALLA_DE_PAGO_YA_MOSTRADA = "pantallaDePagoYaMostrada"

/**
 * Check if this build uses the Nexgo payment route (AngelPay flow) instead of Blumon route.
 * Determined by BuildConfig.ENABLE_PAX_SDK which is set per Gradle flavor:
 * - sandbox/production → true (Blumon SDK)
 * - nexgo → false (AngelPay flow route)
 * - tutorialEmu → false (no payment processing)
 */
private fun isAppToAppPayment(): Boolean = !com.jaac.avoqado_tpv.BuildConfig.ENABLE_PAX_SDK

/**
 * Get the appropriate payment route based on build flavor.
 * - ENABLE_PAX_SDK=false (nexgo) → AngelPayPayment (SDK/fallback flow)
 * - ENABLE_PAX_SDK=true (sandbox/production) → Payment (Blumon SDK)
 */
private fun getPaymentRoute(): String {
    return if (isAppToAppPayment()) NavRoute.AngelPayPayment.route else NavRoute.Payment.route
}
