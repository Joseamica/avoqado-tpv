package com.jaac.avoqado_tpv.features.payment.presentation.angelpay

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.jaac.avoqado_tpv.features.calificacion.preguntaYaPagada
import com.jaac.avoqado_tpv.features.calificacion.ticketPorCalificar
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.angelpay.angelpaysdk.AngelPayPaymentContract
import com.angelpay.angelpaysdk.models.PaymentResult
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoBrandLoader
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoLoadingOverlay
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTextField
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.core.util.ForegroundRecoveryGate
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthState
import com.jaac.avoqado_tpv.features.payment.domain.AuthWatchdogLevel
import com.jaac.avoqado_tpv.features.payment.presentation.AplicarLaRevision
import com.jaac.avoqado_tpv.features.payment.presentation.ConfirmarEfectivo
import com.jaac.avoqado_tpv.features.payment.presentation.CobroDeMesa
import com.jaac.avoqado_tpv.features.payment.presentation.PreparandoLaTarjeta
import com.jaac.avoqado_tpv.features.payment.presentation.SalirSolaSiNoHayNadaQueElegir
import com.jaac.avoqado_tpv.features.payment.presentation.decidirSiSaleSola
import com.jaac.avoqado_tpv.features.payment.presentation.rememberPuertaDelLector
import com.jaac.avoqado_tpv.features.payment.presentation.tarjetaEncendida
import com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos
import com.jaac.avoqado_tpv.features.payment.presentation.MerchantSelectionContent
import com.jaac.avoqado_tpv.features.payment.presentation.TipScreen
import com.jaac.avoqado_tpv.features.payment.presentation.components.CryptoPaymentLoadingScreen
import com.jaac.avoqado_tpv.features.payment.presentation.components.CryptoPaymentQrScreen
import com.jaac.avoqado_tpv.features.payment.presentation.components.PaymentApprovedScreen
import com.jaac.avoqado_tpv.features.payment.presentation.watchdogMessage
import com.jaac.avoqado_tpv.features.verification.presentation.PROOF_SALE_QUEUED_MESSAGE
import com.jaac.avoqado_tpv.features.verification.presentation.proofOfSaleMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import timber.log.Timber

private const val PAX_A910S = "spec:width=720px,height=1280px,dpi=320"

/**
 * AngelPay Payment Screen — full pre-payment UX matching Blumon flow.
 *
 * **COMPLETELY ISOLATED from Blumon PaymentScreen.**
 * Uses its own ViewModel (AngelPayPaymentViewModel) and state machine.
 *
 * **Flow:**
 * Idle → [Tip] → Merchant Selection → Card/Cash → Success
 *
 * Reuses: TipScreen, MerchantSelectionContent, PaymentApprovedScreen.
 */
@Composable
fun AngelPayPaymentScreen(
    initialAmount: String?,
    orderId: String? = null,
    orderNumber: String? = null,
    // 📸 Serialized inventory (SIM) sale — all default off; a normal payment passes nothing.
    // Proof-of-sale photos are NOT captured here — they're taken AFTER the charge, on
    // the success screen (mirrors Blumon's post-payment "Vinculación" flow exactly).
    serialNumber: String? = null,
    isPortabilidad: Boolean = false,
    skipReview: Boolean = false,
    // 📡 Values already selected in the POS. Skipping the local screens must not discard them.
    externalTipCents: Long? = null,
    externalRating: Int? = null,
    externalSkipReview: Boolean = false,
    // 🪑 D9 (12-nov): la propina que el mesero escribió en Mesas (centavos). Se cobra sin volver a preguntarla; la
    // calificación sigue igual. Sólo la pone la costura de Mesas; null o ≤ 0 = el camino de siempre.
    propinaYaElegidaCents: Long? = null,
    // 🪑 hz:d9cc7052:D2: el cobro viene de «Cobrar mesa». null = cualquier otro cobro, sin cambios.
    cobroDeMesa: CobroDeMesa? = null,
    // 📡 POS→TPV terminal arbitration: set only when this charge was initiated by the POS over
    // Socket.IO (source "SOCKET" + the request id the caller long-polls on). Null for a normal
    // device-initiated charge. Passed straight to the VM so the terminal outcome reports back.
    paymentSource: String? = null,
    socketRequestId: String? = null,
    // 💵 D2 «Cobrar sin red»: el cobro sólo puede ir en efectivo (llegó sin red desde Cobrar).
    soloEfectivo: Boolean = false,
    ventaLocalJson: String? = null,
    // 🧾 Tienda híbrida: el cobro es de este folio («Folio W7K3P · Ana» bajo el monto, mockup 2d).
    folio: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio? = null,
    onNavigateBack: () -> Unit,
    onNavigateHome: () -> Unit,
    /**
     * Deep-link to the unified Pagos list with the just-made payment's
     * detail bottom sheet auto-opened. Triggered from the success screen's
     * "Ver en Pagos" button. Receives the recorded paymentId from the
     * success state's receipt (null-safe — button hides if no paymentId).
     */
    onViewInPayments: (paymentId: String) -> Unit = {},
    onNavigateToShifts: () -> Unit = {},
    /**
     * Optional override for the "Nuevo Cobro" success-screen button. When
     * null (default), the button pops back to wherever brought us here
     * (legacy Pago Rápido / Órdenes flow). When set, takes over to route
     * the operator to the unified Cobrar Checkout — used by the Cobrar
     * flow so the success screen returns to the new cart with a fresh
     * `CheckoutViewModel` instead of the legacy entry points.
     */
    onStartNewPaymentOverride: (() -> Unit)? = null,
    /**
     * Texto del boton principal de la pantalla de exito. Lo decide la navegacion, que es
     * quien sabe el origen del cobro (mesa / carrito / cobro rapido) — igual que
     * `resolveSuccessRouting` en el riel Blumon.
     */
    newPaymentLabel: String = "Nuevo Pago",
    /**
     * D36: en una venta de Cobrar, el atrás del SISTEMA hace lo mismo que la flecha de arriba en el asistente y tras un error,
     * cancelado o la espera inicial (antes salía directo a Cobrar sin pasar por [onNavigateBack]). Los demás flujos (Pago rápido,
     * Mesas, folios, cobro del POS) no cambian: por default es false (Codex D36 r2 #7).
     */
    atrasDelSistemaComoLaFlecha: Boolean = false,
    viewModel: AngelPayPaymentViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // D8 (hz:1d10e3f9:D8): sin «Cobrar» la tarjeta, el efectivo y la cripto salen en gris ANTES de pedir la tarjeta.
    val motivoSinPermiso = com.jaac.avoqado_tpv.features.permissions.presentation.rememberMotivoSinPermisoDeCobrar()
    val merchants by viewModel.merchants.collectAsStateWithLifecycle()
    val currentMerchant by viewModel.currentMerchant.collectAsStateWithLifecycle()
    // 🧭 MERCHANT_ROUTING_RULES: eligibility for the charge in progress (drives filter + banner)
    val merchantRouting by viewModel.merchantRouting.collectAsStateWithLifecycle()
    val avisoDeCuenta by viewModel.avisoDeCuenta.collectAsStateWithLifecycle()
    val isSendingReceipt by viewModel.isSendingReceipt.collectAsStateWithLifecycle()
    val sendReceiptMessage by viewModel.sendReceiptMessage.collectAsStateWithLifecycle()

    // Task 34 — D2 / D6 banner + switcher state (spec §6.8, §18.1)
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val activeAngelPayMerchantId by viewModel.activeAngelPayMerchantId.collectAsStateWithLifecycle()
    val cachedMerchants by viewModel.cachedMerchants.collectAsStateWithLifecycle(initialValue = emptyList())
    val inFlightSwitch by viewModel.inFlightSwitch.collectAsStateWithLifecycle()
    val selectionInProgress by viewModel.selectionInProgress.collectAsStateWithLifecycle()
    val cuentaEnTrabajo by viewModel.cuentaEnTrabajo.collectAsStateWithLifecycle()
    val reintentandoAngelPay by viewModel.reintentandoAngelPay.collectAsStateWithLifecycle()
    // 🛑 Lo que el POS hizo con este cobro (canceló, o llegó tarde). Null = no hay nada que decir.
    val mensajeDelPos by viewModel.mensajeDelPos.collectAsStateWithLifecycle()
    val activeMerchantName = cachedMerchants.firstOrNull { it.id == activeAngelPayMerchantId }?.name
        ?: currentMerchant?.takeIf { m -> runCatching { m.requireAngelpayMerchantId() }.getOrNull() == activeAngelPayMerchantId }?.displayName // sin la lista de AngelPay salía «AngelPay: —»

    // 🪑 hz:d9cc7052:D2: por aquí pasa TODO lo que abre el lector. Fuera de Mesas está siempre abierta.
    val puerta = rememberPuertaDelLector(cobroDeMesa, antesDeRegresar = viewModel::resetPayment)
    // D3: si la cuenta elegida no puede cobrar esta venta, la lista se queda a la vista con las permitidas (ver [selectorDeCuentas]) mientras
    // la Nexgo pasa sola a la permitida.
    val selector = selectorDeCuentas(
        todas = merchants,
        reglas = merchantRouting,
        elegida = currentMerchant,
        sesionPideElegir = authState is AngelPayAuthState.SelectingMerchant,
    )
    // T26: la auth en fondo apaga Tarjeta pero no Efectivo (ver AngelPayMetodosDePago.kt).
    val bloqueo = bloqueoDeMetodosDePago(selectionInProgress = selectionInProgress, inFlightSwitch = inFlightSwitch, authState = authState)
    // 🧭 D3: una cuenta que la regla excluye no cuenta como elegida: «Tarjeta» queda apagada con ella.
    val cuentaDelBoton = currentMerchant.takeIf { selector.elegidaPermitida }
    val tarjetaDeEstaPantalla: Boolean? = (state as? AngelPayPaymentState.SelectingMerchant)
        ?.let { tarjetaEncendida(motivoSinPermiso ?: it.motivoSinTarjeta, bloqueo.tarjeta, cuentaDelBoton) }
    AplicarLaRevision(puerta, tarjetaDeEstaPantalla)
    ConfirmarEfectivo(puerta, tarjetaDeEstaPantalla)
    // hz:77a30fe8:D2: si el motivo aparece con «¿Confirmas que el cliente pagará $X en efectivo?» o la revisión abierta, se quita. Un cobro que
    // ya empezó no pasa por aquí: termina y se ve su resultado.
    LaunchedEffect(motivoSinPermiso) { if (motivoSinPermiso != null) puerta.soltar() }
    val preparandoLaTarjeta = puerta.ocupada || (puerta.puedeSalirSola && state is AngelPayPaymentState.SelectingMerchant)

    // Toast for receipt send result
    val context = LocalContext.current
    LaunchedEffect(sendReceiptMessage) {
        sendReceiptMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            viewModel.clearSendReceiptMessage()
        }
    }

    // ActivityResultLauncher for AngelPay intent
    val angelPayLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        Timber.d("🔶 [AngelPay] ActivityResult received | resultCode=${result.resultCode}")
        if (result.resultCode == Activity.RESULT_OK) {
            ForegroundRecoveryGate.arm(
                durationMs = 4500L,
                reason = "angelpay_app_to_app_result_ok",
            )
        }
        viewModel.onAngelPayResult(result.resultCode, result.data)
    }
    val angelPaySdkLauncher = rememberLauncherForActivityResult(
        contract = AngelPayPaymentContract(),
    ) { result: PaymentResult ->
        Timber.d("🔶 [AngelPay SDK] ActivityResult received | approved=${result.approved}")
        if (result.approved) {
            ForegroundRecoveryGate.arm(
                durationMs = 4500L,
                reason = "angelpay_sdk_approved",
            )
        }
        viewModel.onAngelPaySdkResult(result)
    }

    // 📡 POS→TPV arbitration: tag the source UNCONDITIONALLY, keyed on the values themselves —
    // exactly the Blumon pattern (PaymentScreen.kt). It used to live inside the
    // `LaunchedEffect(initialAmount) { if (... && state is Idle) }` block below, which made the
    // tag hostage to that block's key AND its Idle guard. When the AngelPay SDK Activity holds the
    // foreground, Android can destroy MainActivity; the NavController then restores the
    // savedStateHandle but the VM is NEW with null fields (it has no SavedStateHandle — see the
    // VM's own backing). If the SDK result lands first, state != Idle, the gated block never
    // re-runs, and the recorded payment carries terminalPaymentRequestId = null while the socket
    // result is never emitted → the server's arbitration row says CANCELLED/FAILED for a charge
    // whose money actually moved, and the 🚨 reconcile alert never fires.
    // Keyed on (paymentSource, socketRequestId) so it re-tags on every recomposition/recreation,
    // regardless of payment state. The VM-side SavedStateHandle backing is the other half.
    LaunchedEffect(paymentSource, socketRequestId) {
        viewModel.setSocketPaymentSource(paymentSource, socketRequestId)
    }

    // 🔴 «Regresar» del error: UNA sola definición para el botón y para la salida automática (Task 10). resetPayment() ANTES
    // de navegar — igual que la flecha del top bar (ver `onNavigationClick`, rama Error): el botón sólo navegaba, así que un
    // cobro empujado por el POS se abandonaba sin avisarle y el POS seguía colgado. Verificado en hardware el 2026-08-10 (N86, E699).
    val regresarDelError: () -> Unit = {
        viewModel.resetPayment()
        onNavigateBack()
    }
    // 🚪 Task 10 (QA en la Nexgo N86, 17-sep): tras liberar un cobro el ViewModel vuelve solo a `Idle`, que aquí es el cargando
    // de «preparando el cobro» y cuyo auto-arranque (abajo) no se vuelve a disparar: la terminal se quedaba en el cargando para
    // siempre. El ViewModel pide entonces UNA salida —evento de una vez: ni se repite al recrear la pantalla ni se pierde si
    // llega sin nadie escuchando— y aquí se convierte en la misma salida que «Regresar». Va antes de los overlays (que hacen
    // `return`) para escuchar en todo estado.
    val salirComoRegresar by rememberUpdatedState(regresarDelError)
    LaunchedEffect(viewModel) {
        recogerSalidaAutomatica(viewModel.salidaAutomatica) { salirComoRegresar() }
    }

    // 🪑 D9: la propina de la mesa se cobra UNA vez por entrada a «Cobrar» (espejo de PaymentScreen): si la pantalla se
    // recrea después de un cobro exitoso y el auto-arranque vuelve a correr, ya no se reaplica.
    var propinaDeMesaCobrada by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state is AngelPayPaymentState.Success || state is AngelPayPaymentState.Queued) propinaDeMesaCobrada = true
    }

    // Auto-start payment when screen opens with amount
    LaunchedEffect(
        initialAmount,
        orderId,
        orderNumber,
        skipReview,
        externalTipCents,
        externalRating,
        externalSkipReview,
        propinaYaElegidaCents,
        soloEfectivo,
        ventaLocalJson,
    ) {
        // 🪑 hz:1450a1e9:D4: la misma marca dice que esta pantalla ya cobró (también el recibo en cola). Si la pantalla se vuelve a
        // montar tras el cobro (otra pantalla encima a media salida de Mesas y luego «atrás»), este arranque corría otra vez y ofrecía
        // la cuenta pagada. Con un cobro hecho, Idle sólo espera la salida.
        if (initialAmount != null && state is AngelPayPaymentState.Idle && !propinaDeMesaCobrada) {
            // 📸 Serialized inventory (SIM) proof-of-sale — no-op for a normal payment
            // (all args default off), so this doesn't change the normal charge flow.
            viewModel.setSerializedSaleInfo(
                serialNumber = serialNumber,
                isPortabilidad = isPortabilidad,
            )
            viewModel.initPayment(
                amount = initialAmount,
                orderId = orderId,
                orderNumber = orderNumber,
                skipReview = externalSkipReview || skipReview,
                externalTipCents = externalTipCents,
                externalRating = externalRating,
                propinaYaElegidaCents = propinaYaElegidaCents.takeUnless { propinaDeMesaCobrada },
                soloEfectivo = soloEfectivo,
                ventaLocalJson = ventaLocalJson,
                folio = folio,  // 🧾 P4: registrado, el ViewModel acepta el folio y prueba la comanda
            )
        }
    }

    // Launch AngelPay when intent is ready
    LaunchedEffect(state) {
        val currentState = state
        when (currentState) {
            is AngelPayPaymentState.LaunchingAngelPaySdk -> {
                // 🔒 D26 (Codex r2 #1): con la app en segundo plano este efecto corre al volver; si en medio venció el lector o se
                // certificó el cese, no se lanza.
                if (!viewModel.confirmarLanzamientoDelSdk()) return@LaunchedEffect
                try {
                    angelPaySdkLauncher.launch(currentState.request)
                    viewModel.onIntentLaunched()
                } catch (e: Exception) {
                    Timber.e(e, "🔶 [AngelPay SDK] Failed to launch SDK payment activity")
                    viewModel.onAngelPayResult(Activity.RESULT_CANCELED, null)
                }
            }
            is AngelPayPaymentState.LaunchingAngelPay -> {
                try {
                    angelPayLauncher.launch(currentState.intent)
                    viewModel.onIntentLaunched()
                } catch (e: Exception) {
                    Timber.e(e, "🔶 [AngelPay] Failed to launch AngelPay app")
                    viewModel.onAngelPayResult(Activity.RESULT_CANCELED, null)
                }
            }
            else -> Unit
        }
    }

    // Track whether to show success animation or success content
    var showApprovedAnimation by remember { mutableStateOf(false) }
    var showSuccessContent by remember { mutableStateOf(false) }

    // Trigger approved animation when entering Success state
    LaunchedEffect(state) {
        // hz:cceb81fb:D1: el recibo «EN COLA» ya dijo «Cobro aprobado»; al llegar su recibo pasa directo, sin repetir la animación.
        if (state is AngelPayPaymentState.Queued) showSuccessContent = true
        if (state is AngelPayPaymentState.Success && !showSuccessContent) {
            showApprovedAnimation = true
        }
    }

    // F-1 (spec §4.2): card charged, backend record still queued for offline sync.
    // Computed directly from `state` (not a remembered/LaunchedEffect-driven flag like
    // the Success animation above) so the bypass below activates on the SAME
    // composition pass `state` becomes Queued — no transient frame through the
    // Scaffold. See AngelPayPaymentState.Queued kdoc for why this must never be Error.
    val queuedState = state as? AngelPayPaymentState.Queued

    // 🔙 Encargo f84e3a (Codex r1 #1 y #2): con el cobro ya hecho el «atrás» del sistema NUNCA sale a la entrada anterior (desde
    // Cobrar, el carrito lleno). Cubre todo el tramo del éxito: el primer cuadro de Success (la animación se enciende en un efecto),
    // la animación, y la espera tras el botón principal (Mesas libera la mesa por red; mientras, la pantalla queda vacía en Idle).
    // Con el recibo a la vista lo atiende AngelPaySuccessContent, que se registra después y por eso gana: hace lo del botón.
    // `huboExito` (Codex r2 #1): tras el botón principal de un cobro EN COLA el estado ya es Idle y no hay banderas de animación ni
    // de recibo; sin esto un segundo «atrás» regresaba al «Cobrar mesa» viejo mientras se libera la mesa. Después de un cobro esta
    // pantalla sólo sale por sus botones.
    var huboExito by rememberSaveable { mutableStateOf(false) } // sobrevive a recrear la pantalla (Codex r4 #3)
    LaunchedEffect(state) {
        if (state is AngelPayPaymentState.Success || state is AngelPayPaymentState.Queued) huboExito = true
    }
    // Registrando (RecordingPayment, ProcessingCash) también (Codex r4 #1): el éxito se publica desde ahí y, hasta que la pantalla
    // se vuelve a pintar, ningún otro manejador lo atendería; el NavHost sacaba la pantalla y regresaba al carrito lleno.
    // LaunchingAngelPaySdk (hz:a5bfc2b4:D1): puede durar unos segundos esperando un papel; saliendo ahí, AngelPay se abría sin pantalla.
    BackHandler(
        enabled = state is AngelPayPaymentState.Success || state is AngelPayPaymentState.Queued ||
            state is AngelPayPaymentState.RecordingPayment || state is AngelPayPaymentState.ProcessingCash ||
            state is AngelPayPaymentState.LaunchingAngelPaySdk ||
            showApprovedAnimation || showSuccessContent || huboExito,
    ) {
        Timber.d("🔙 [AngelPay] «atrás» abriendo el lector, o en el tramo del éxito sin recibo a la vista: se ignora")
    }

    // Ya pagado se le pregunta al cliente (founder, 25-dic-2026); mientras no haya pregunta, la pantalla es la de siempre.
    val pregunta = (state as? AngelPayPaymentState.Success)?.let { exito ->
        preguntaYaPagada(
            ticketPorCalificar(
                recibo = exito.receipt,
                noAplica = viewModel.isSerializedSale || exito.aviso != null || exito.pendingSyncMessage != null,
                calificadaEnElPos = externalRating,
                skipReview = skipReview,
                externalSkipReview = externalSkipReview,
            ),
        )
    }

    // ── Full-screen overlays (no scaffold) ───────────────────────────
    when {
        // 🪑 hz:1450a1e9:D6: con el cobro hecho, Idle sólo espera la salida («Nueva Orden» de Mesas libera la mesa y luego va al
        // plano). Antes caía en la rama del éxito sin estado que pintar y la Nexgo enseñaba la pantalla vacía; ahora, como la PAX.
        propinaDeMesaCobrada && state is AngelPayPaymentState.Idle -> {
            Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                AvoqadoLoadingOverlay(message = "Un momento...")
            }
            return
        }

        // Approved animation overlay
        showApprovedAnimation && !showSuccessContent -> {
            val successState = state as? AngelPayPaymentState.Success
            val formattedTotal = remember(successState?.amount, successState?.tipAmount) {
                val subtotal = successState?.amount?.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
                val tip = successState?.tipAmount?.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
                "$${String.format(java.util.Locale.US, "%,.2f", subtotal.add(tip))}"
            }

            PaymentApprovedScreen(
                amount = formattedTotal,
                onAnimationComplete = {
                    showApprovedAnimation = false
                    showSuccessContent = true
                },
            )
            return
        }

        // Queued content — a SUCCESS with a caveat, not an error. No confetti (this
        // isn't a normal charge): straight to the same full-bleed chrome as a real
        // Success, with an amber "don't recharge" note under the amount. Rendered
        // pre-Scaffold like Success (AngelPaySuccessContent applies its own
        // statusBarsPadding; nesting it inside the Scaffold's paddingValues would
        // double the top inset AND duplicate the Home/Nuevo-Cobro header under the
        // AvoqadoTopBar). Do NOT reuse ErrorContent here — the whole point is no red.
        queuedState != null -> {
            AngelPaySuccessContent(
                state = AngelPayPaymentState.Success(
                    authCode = queuedState.authCode,
                    amount = queuedState.amount,
                    tipAmount = queuedState.tipAmount,
                    receipt = null, // Not recorded yet — QR/print/email/WhatsApp stay hidden.
                    referenceNumber = queuedState.referenceNumber,
                    orderId = queuedState.orderId,
                    orderNumber = queuedState.orderNumber,
                ),
                showReceiptScreen = false,
                onPrintReceipt = {},
                pendingSyncMessage = queuedState.message,
                registroConfirmado = queuedState.registrado,
                isSerializedFlow = viewModel.isSerializedSale,
                isPortabilidad = isPortabilidad,
                canTakeProofOfSalePhoto = false,
                proofOfSaleMessage = PROOF_SALE_QUEUED_MESSAGE,
                onNavigateHome = {
                    viewModel.resetPayment()
                    onNavigateHome()
                },
                newPaymentLabel = newPaymentLabel,
                onStartNewPayment = {
                    viewModel.resetPayment()
                    if (onStartNewPaymentOverride != null) {
                        onStartNewPaymentOverride()
                    } else {
                        onNavigateBack()
                    }
                },
            )
            return
        }

        // Success content (after animation)
        showSuccessContent -> {
            val successState = state as? AngelPayPaymentState.Success
            if (successState != null) {
                LaunchedEffect(successState.referenceNumber) { viewModel.marcarExitoDeVentaLocalMostrado() }
                // Por el cobro y no por la cuenta: una venta sin red o de «Otro importe» no trae su cuenta, y una dividida es de varios.
                val pago = pagoDelTicket(successState)
                // Se pregunta cada vez que se abre el envío: ya cobrado, en la tablet todavía le agregan o le cambian el cliente.
                var vecesAbierto by remember { mutableIntStateOf(0) }
                var clienteDeLaVenta by remember(pago, vecesAbierto) { mutableStateOf<Customer?>(null) }
                LaunchedEffect(pago, vecesAbierto) { if (vecesAbierto > 0) clienteDeLaVenta = viewModel.clienteDelCobro(pago) }
                val isPrinting by viewModel.isPrinting.collectAsStateWithLifecycle()
                val isUploadingProofOfSale by viewModel.isUploadingProofOfSale.collectAsStateWithLifecycle()
                val proofOfSaleComplete by viewModel.proofOfSaleComplete.collectAsStateWithLifecycle()
                val proofSlotStates by viewModel.proofSlotStates.collectAsStateWithLifecycle()
                val linkingNumberEnabled by viewModel.linkingNumberEnabled.collectAsStateWithLifecycle()
                val proofPaymentId = com.jaac.avoqado_tpv.features.verification.presentation.proofOfSalePaymentId(successState.receipt)
                AngelPaySuccessContent(
                    state = successState,
                    pregunta = pregunta,
                    showReceiptScreen = viewModel.showReceiptScreen,
                    showPrintButton = viewModel.canPrintReceipt,
                    onPrintReceipt = { viewModel.printReceipt(successState.receipt) },
                    isPrinting = isPrinting,
                    onSendReceiptEmail = viewModel::sendReceiptByEmail,
                    onSendReceiptWhatsApp = viewModel::sendReceiptByWhatsApp,
                    isSendingReceipt = isSendingReceipt,
                    clienteDeLaVenta = clienteDeLaVenta,
                    onAbrirEnvio = { vecesAbierto++ },
                    // 📸 Serialized (SIM) sale — post-payment proof-of-sale, mirrors Blumon.
                    // isSerializedFlow false for a normal payment → success screen is
                    // byte-identical to before (QR always shown).
                    isSerializedFlow = viewModel.isSerializedSale,
                    isPortabilidad = isPortabilidad,
                    isUploadingProofOfSale = isUploadingProofOfSale,
                    proofOfSaleComplete = proofOfSaleComplete,
                    // 📸 Bloque 0. Sin paymentId (la venta quedó en cola) no se deja tomar la foto, que antes se tiraba
                    // sin avisar: se manda a «Pendientes», igual que la PAX.
                    canTakeProofOfSalePhoto = proofPaymentId != null,
                    proofOfSaleMessage = if (proofPaymentId == null) {
                        PROOF_SALE_QUEUED_MESSAGE
                    } else {
                        proofOfSaleMessage(proofSlotStates, isPortabilidad)
                    },
                    onProofOfSalePhotoTaken = { photoPath, slot, number ->
                        // Se encola con el número de su ranura (archivo y fila antes de la red); la sube PaymentSyncWorker.
                        if (proofPaymentId != null) {
                            viewModel.confirmProofOfSalePhoto(photoPath, proofPaymentId, slot, number)
                        }
                    },
                    // 📸 C7: el campo del número (interruptor features.linkingNumber) y la pregunta de repetido.
                    linkingNumberEnabled = linkingNumberEnabled,
                    numberCapture = viewModel.numberCapture,
                    proofNumber = viewModel::proofNumber,
                    proofVerificationId = viewModel.proofVerificationId(),
                    onRetakeProofOfSalePhoto = viewModel::retakeProofOfSalePhoto,
                    // Checkpoint 2 (E4): una segunda captura con ganador acreditado NO es un éxito limpio — el mismo
                    // renglón ámbar «no lo vuelvas a cobrar» que ya usa el registro pendiente.
                    pendingSyncMessage = successState.aviso ?: successState.pendingSyncMessage,
                    onNavigateHome = {
                        viewModel.resetPayment()
                        onNavigateHome()
                    },
                    onViewInPayments = { paymentId ->
                        onViewInPayments(paymentId)
                    },
                    newPaymentLabel = newPaymentLabel,
                    onStartNewPayment = {
                        // 🔴 NAVEGAR PRIMERO, resetear despues. Al reves se veia un destello:
                        // `showSuccessContent = false` apagaba el bypass del overlay mientras
                        // el state seguia en Success, la composicion caia a la rama Success de
                        // este Scaffold —`LoadingContent("Pago exitoso")`— y salia un SPINNER
                        // sobre un pago YA TERMINADO. La rama vecina de Queued dice
                        // "defensive only, esto nunca deberia renderizar": si renderizaba.
                        // Tampoco se apagan las banderas a mano: viven en `remember` de esta
                        // pantalla y mueren cuando la navegacion la desmonta.
                        if (onStartNewPaymentOverride != null) {
                            onStartNewPaymentOverride()
                        } else {
                            onNavigateBack()
                        }
                        viewModel.resetPayment()
                    },
                )
            }
            return
        }
    }

    // ── Top bar title based on state ─────────────────────────────────
    val topBarTitle = when (val estadoDelTitulo = state) {
        is AngelPayPaymentState.CollectingTip -> "Propina"
        is AngelPayPaymentState.SelectingMerchant -> "Forma de pago"
        is AngelPayPaymentState.WaitingForResult,
        is AngelPayPaymentState.LaunchingAngelPay,
        is AngelPayPaymentState.LaunchingAngelPaySdk -> "Procesando"
        is AngelPayPaymentState.RecordingPayment,
        is AngelPayPaymentState.ProcessingCash -> "Registrando"
        // SDK 1.0.19: un «no se cobró» cierto no es un error del pago — es un hecho, y la barra lo dice igual que el cuerpo.
        is AngelPayPaymentState.Error -> if (estadoDelTitulo.noSeCobro) TextosNoSeCobro.TITULO else "Error"
        is AngelPayPaymentState.ResultadoIncierto -> "Sin confirmar"
        is AngelPayPaymentState.Cancelled -> "Cancelado"
        else -> "Cobro AngelPay"
    }

    // Show top bar for pre-payment states and error/cancelled. Queued is excluded
    // alongside Success (fix round 1, minor finding): the overlay bypass above renders it
    // full-bleed with no Scaffold, and the defensive in-Scaffold fallback below supplies
    // its own exit — an AvoqadoTopBar here would show a title that falls through to
    // "Cobro AngelPay" and a back arrow wired to nothing (`onNavigationClick`'s `when`
    // has no Queued branch, so it silently no-ops).
    val showTopBar = state !is AngelPayPaymentState.Success && state !is AngelPayPaymentState.Queued

    // D36 (Codex r1 #5 y r2 #5/#7): en una venta de Cobrar, el «atrás» del SISTEMA hace lo mismo que la flecha de arriba en estos
    // estados (antes salía directo a Cobrar sin pasar por `onNavigateBack` y la venta ya creada quedaba abierta para siempre). En los
    // demás estados y en los demás flujos no se toca: el atrás del sistema sigue como hoy.
    BackHandler(
        // f84e3a: después de un cobro, nunca (lo atiende el manejador del tramo del éxito, arriba).
        enabled = atrasDelSistemaComoLaFlecha && !huboExito && (
            state is AngelPayPaymentState.CollectingTip ||
                state is AngelPayPaymentState.SelectingMerchant ||
                state is AngelPayPaymentState.Error ||
                state is AngelPayPaymentState.Cancelled ||
                state is AngelPayPaymentState.Idle
            ),
    ) {
        when (state) {
            is AngelPayPaymentState.CollectingTip,
            is AngelPayPaymentState.SelectingMerchant ->
                if (preparandoLaTarjeta) puerta.soltar() else if (!viewModel.goBackOneStep()) onNavigateBack()
            else -> {
                viewModel.resetPayment()
                onNavigateBack()
            }
        }
    }

    // ── Scaffold with AvoqadoTopBar (matching Blumon) ────────────────
    Scaffold(
        topBar = {
            if (showTopBar) {
                AvoqadoTopBar(
                    title = topBarTitle,
                    onNavigationClick = {
                        when (state) {
                            is AngelPayPaymentState.CollectingTip,
                            is AngelPayPaymentState.SelectingMerchant -> {
                                if (preparandoLaTarjeta) {
                                    puerta.soltar()  // 🪑 todavía no hay lector: queda «Método de Pago»
                                } else if (!viewModel.goBackOneStep()) {
                                    onNavigateBack()
                                }
                            }
                            is AngelPayPaymentState.Error,
                            is AngelPayPaymentState.Cancelled,
                            is AngelPayPaymentState.Idle -> {
                                viewModel.resetPayment()
                                onNavigateBack()
                            }
                            // 🔴 Se puede SALIR (secuestrar la terminal por un cobro sin
                            // confirmar sería peor), pero sin `resetPayment()`: esa limpieza
                            // avisaría "cancelado" al POS sobre un cobro que quizá sí pasó.
                            // El desenlace lo cierra la verificación o el vigilante del
                            // servidor, que para eso tiene el estado UNKNOWN.
                            is AngelPayPaymentState.ResultadoIncierto -> onNavigateBack()
                            else -> { /* No back during processing */ }
                        }
                    },
                )
            }
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            // Auth banner + merchant context show ONLY on the "Método de Pago"
            // (SelectingMerchant) step. On the Rating/Tip steps they were
            // confusing and redundant: the cashier picks/switches the merchant on
            // the payment-method step via MerchantSelectionContent's full picker
            // (account selector + per-merchant radios). The quick-switch chip was
            // removed for the same reason — the picker is the canonical switcher,
            // so a chip on Rating/Tip just added noise. (User feedback 2026-05-27.)
            if (state is AngelPayPaymentState.SelectingMerchant) {
                AngelPayAuthBanner(
                    state = authState,
                    activeMerchantName = activeMerchantName,
                    // T26: la Nexgo atorada tras un arranque sin red se puede reintentar aquí.
                    onRetry = { viewModel.retryAngelPayAuth() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
            when (val currentState = state) {
                is AngelPayPaymentState.Idle -> {
                    if (initialAmount == null) {
                        Text(
                            text = "No se recibio monto para cobrar",
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        AvoqadoBrandLoader(size = 72.dp)
                    }
                }

                is AngelPayPaymentState.CollectingTip -> {
                    TipScreen(
                        subtotal = currentState.amount,
                        selectedTipPercentage = currentState.selectedTipPercentage,
                        customTipAmount = if (currentState.selectedTipPercentage == null &&
                            currentState.tipAmount != "0") currentState.tipAmount else null,
                        tipSuggestions = viewModel.tipSuggestions,
                        defaultTipPercentage = viewModel.defaultTipPercentage,
                        // Update display only (no advance)
                        onTipSelectionChanged = { percentage ->
                            viewModel.updateTipSelection(percentage)
                        },
                        onCustomTipChanged = { customTip ->
                            viewModel.updateCustomTip(customTip)
                        },
                        // Advance on "Continuar" press
                        onTipPercentageSelected = { percentage ->
                            viewModel.updateTipSelection(percentage)
                            viewModel.selectTipAndProceed(
                                amount = currentState.amount,
                                rating = currentState.rating,
                                tipAmount = currentState.tipAmount,
                            )
                        },
                        onCustomTipSelected = { customTip ->
                            viewModel.updateCustomTip(customTip)
                            viewModel.selectTipAndProceed(
                                amount = currentState.amount,
                                rating = currentState.rating,
                                tipAmount = customTip,
                            )
                        },
                        onContinue = {
                            viewModel.selectTipAndProceed(
                                amount = currentState.amount,
                                rating = currentState.rating,
                                tipAmount = currentState.tipAmount,
                            )
                        },
                        onSkipTip = {
                            viewModel.skipTip(currentState.amount, currentState.rating)
                        },
                        onNavigateBack = null, // Back handled by Scaffold top bar
                    )
                }

                is AngelPayPaymentState.SelectingMerchant -> {
                    // 🧭 MERCHANT_ROUTING_RULES: show only eligible accounts (unless show-all) + banner.
                    val routing = merchantRouting
                    val visibleMerchants = selector.cuentas
                    // D3: el aviso de la cuenta permitida manda sobre el de «mostrando todas» (no salen juntos: ése es sin filtro).
                    val routingBanner = avisoDeCuenta ?: if (routing?.showFallbackBanner == true) {
                        "Mostrando todas las cuentas: ninguna regla de cobro aplica a esta venta."
                    } else null
                    val conCripto = viewModel.showCryptoOption &&
                        CobroRemotoDelPos.permiteEfectivoYCripto(paymentSource) && motivoSinPermiso == null
                    SalirSolaSiNoHayNadaQueElegir(
                        puerta = puerta,
                        decision = decidirSiSaleSola(
                            cuentas = visibleMerchants.size,
                            reglaContestada = routing != null,
                            conMeses = false,  // en la Nexgo los meses no se eligen aquí
                            conCripto = conCripto,
                            sinTarjeta = motivoSinPermiso != null || currentState.motivoSinTarjeta != null || authState is AngelPayAuthState.AuthError,
                            tarjetaEncendida = tarjetaDeEstaPantalla == true,
                        ),
                    ) {
                        viewModel.startCardPayment()
                    }
                    if (preparandoLaTarjeta) {
                        PreparandoLaTarjeta(currentState.totalAmount, currentState.subtotal, currentState.tipAmount, efectivo = puerta.esEfectivo)
                    } else MerchantSelectionContent(
                        subtotalAmount = currentState.subtotal,
                        totalAmount = currentState.totalAmount,
                        tipAmount = currentState.tipAmount,
                        rating = currentState.rating,
                        merchants = visibleMerchants,
                        // 🧭 D3: una cuenta que la regla excluye no se pasa como elegida: «Tarjeta» queda apagada con ella (el
                        // ViewModel tampoco arranca el SDK: startCardPayment) hasta que la Nexgo pase a la permitida.
                        currentMerchant = cuentaDelBoton,
                        // Multi-AngelPay accounts per venue (2026-05-19): block
                        // Tarjeta/Efectivo/Cripto while a merchant switch is in
                        // flight. Two distinct flight sources, both need to be
                        // covered or `startCardPayment` can beat the in-flight
                        // `selectMerchant` and trigger SwitchBlockedDuringCharge:
                        //   1. `inFlightSwitch != null` — SDK `switchMerchant`
                        //      is mid-call (the merchant-level switch, ≤ ANGELPAY_SWITCH_TIMEOUT_MS)
                        //   2. `authState is Authenticating` — `switchAccount`
                        //      is mid-call (the account-level swap, can take
                        //      30-60s under AngelPay QA timeouts with the
                        //      5-attempt backoff). selectMerchant chains:
                        //      switchAccount → switchActiveMerchant — if the
                        //      operator taps Tarjeta during the first phase,
                        //      `_currentMerchant` is reverted to null and the
                        //      record-payment call goes out without a
                        //      merchantAccountId → backend 400. Reproduced
                        //      2026-05-19 with contacto@avoqado.io pick.
                        // Three sources, all need to be `false` for the
                        // payment buttons to be enabled. The third one
                        // (`selectionInProgress`) closes the race window
                        // BEFORE either of the other two fires — set
                        // synchronously at the start of `selectMerchant`.
                        merchantSwitchingLoading = bloqueo.tarjeta,
                        cashSwitchingLoading = bloqueo.efectivo,
                        mostrarEspera = hayEsperaDeCuenta(selectionInProgress, inFlightSwitch, authState, cuentaEnTrabajo, reintentandoAngelPay),
                        onSelectMerchant = { viewModel.selectMerchant(it) },
                        onStartPayment = { puerta.abrir { viewModel.startCardPayment() } },
                        onStartCashPayment = { puerta.cobrarEnEfectivo(currentState.totalAmount) { viewModel.startCashPayment() } },
                        onStartCryptoPayment = { viewModel.processCryptoPayment(currentState.totalAmount) },
                        onNavigateBack = null, // Back handled by Scaffold top bar
                        // 🛑 Efectivo y cripto NO se ofrecen en un cobro que pidió el POS: la terminal los
                        // cobra y registra por su cuenta, pero el servidor sólo cierra la solicitud con
                        // TARJETA (interino mientras el founder decide — ver [CobroRemotoDelPos]).
                        showCashOption = CobroRemotoDelPos.permiteEfectivoYCripto(paymentSource) && motivoSinPermiso == null,
                        showCryptoOption = conCripto,
                        hideAccountSelector = selector.ocultarLista,
                        mostrarListaConUnaCuenta = !selector.ocultarLista,
                        // 🧭 MERCHANT_ROUTING_RULES: "showing all accounts" notice when no rule matched
                        avisoDeFalla = puerta.aviso,
                        routingBannerMessage = routingBanner,
                        // 💵 D2 «Cobrar sin red»: sólo efectivo (tarjeta y cripto en gris con el motivo). Va
                        // directo a MerchantSelectionContent y NO por bloqueoDeMetodosDePago (AngelPayMetodosDePago.kt):
                        // ése es para operaciones de la sesión de AngelPay en vuelo y su efectivo sí se apaga; el motivo
                        // nunca apaga el efectivo. Hueco PREVIO, sin tocar: con authState Authenticating el efectivo
                        // también queda apagado (T26, 2026-05-19), aunque sea sin red.
                        motivoSinTarjeta = motivoSinPermiso ?: currentState.motivoSinTarjeta,
                        folio = folio,
                    )
                }

                // 🪙 CRYPTO: Generating QR (loading from backend)
                is AngelPayPaymentState.GeneratingCryptoQR -> {
                    CryptoPaymentLoadingScreen(totalAmount = currentState.totalAmount)
                }

                // 🪙 CRYPTO: Awaiting customer payment (showing QR)
                is AngelPayPaymentState.AwaitingCryptoPayment -> {
                    CryptoPaymentQrScreen(
                        paymentUrl = currentState.paymentUrl,
                        totalAmount = currentState.totalAmount,
                        expiresInSeconds = currentState.expiresInSeconds,
                        onCancel = { viewModel.cancelCryptoPayment() },
                        onTimeout = { viewModel.handleCryptoTimeout() },
                    )
                }

                is AngelPayPaymentState.LaunchingAngelPay -> {
                    LoadingContent(message = "Abriendo AngelPay...")
                }
                is AngelPayPaymentState.LaunchingAngelPaySdk -> {
                    LoadingContent(message = "Abriendo AngelPay SDK...")
                }

                is AngelPayPaymentState.WaitingForResult -> {
                    LoadingContent(
                        message = currentState.message,
                        subtitle = "No cierres esta pantalla",
                        largeSpinner = true,
                        // 🔴 Vigilante de autorizacion (riel AngelPay/NEXGO): banda no
                        // bloqueante, NONE en el camino feliz -> sin cambio visual.
                        watchdogLevel = currentState.watchdogLevel,
                    )
                }

                // Task 32 — D2 transient states. UI polish (banner / merchant
                // pill flip) lives in Task 33; for now render the same loading
                // skeleton as WaitingForResult so the screen stays responsive.
                is AngelPayPaymentState.Switching -> {
                    LoadingContent(
                        message = "Cambiando de merchant…",
                        subtitle = "No cierres esta pantalla",
                        largeSpinner = true,
                    )
                }

                // T26: autenticando AngelPay antes de cobrar (tras un arranque sin red).
                is AngelPayPaymentState.ConectandoAngelPay -> {
                    LoadingContent(
                        message = "Conectando con AngelPay…",
                        subtitle = "No cierres esta pantalla",
                        largeSpinner = true,
                    )
                }

                is AngelPayPaymentState.Charging -> {
                    LoadingContent(
                        message = "Procesando cobro…",
                        subtitle = "No cierres esta pantalla",
                        largeSpinner = true,
                    )
                }

                // Checkpoint 2 · N1: anunciando el intento al servidor (≤ 4 s) antes de tocar el SDK. Pre-dinero.
                is AngelPayPaymentState.LinkingAttempt -> {
                    LoadingContent(
                        message = "Confirmando con Avoqado…",
                        subtitle = "No cierres esta pantalla",
                        largeSpinner = true,
                    )
                }

                is AngelPayPaymentState.ProcessingCash -> {
                    LoadingContent(message = currentState.message)
                }

                is AngelPayPaymentState.RecordingPayment -> {
                    LoadingContent(message = currentState.message)
                }

                is AngelPayPaymentState.Success -> {
                    LoadingContent(message = "Pago exitoso")
                }

                is AngelPayPaymentState.Queued -> {
                    // Defensive only — the overlay `when` above (bypassing this Scaffold)
                    // intercepts Queued on the same composition pass, same as it does for
                    // Success; this should never actually render. Fix round 1: it used to be
                    // LoadingContent — an indeterminate spinner on a FINISHED payment, with no
                    // top bar exit (title falls through, back arrow no-ops) and no in-content
                    // exit either — a stuck screen if the bypass regresses. QueuedFallbackContent
                    // is a self-contained, working exit instead. NEVER ErrorContent — no red.
                    QueuedFallbackContent(
                        message = currentState.message,
                        onGoHome = {
                            viewModel.resetPayment()
                            onNavigateHome()
                        },
                    )
                }

                is AngelPayPaymentState.ResultadoIncierto -> {
                    ResultadoInciertoContent(
                        state = currentState,
                        onDeclarar = { pin -> viewModel.declararSinTarjeta(pin) },
                        onConsultarDeNuevo = { viewModel.consultarDeNuevo() },
                        onGoBack = onNavigateBack,
                    )
                }

                is AngelPayPaymentState.Error -> {
                    ErrorContent(
                        state = currentState,
                        // 🔁 Retry re-attempts the SAME charge (card → relaunch
                        // card; crypto → new QR) instead of restarting the flow
                        // at rating/tip. Pre-flight errors fall back to the
                        // payment-method step. (User feedback 2026-05-30.)
                        onRetry = { viewModel.retryAfterError() },
                        // «Regresar»: la MISMA salida que la automática tras liberar un cobro (definida
                        // arriba, con su porqué: resetPayment() ANTES de navegar).
                        onGoBack = regresarDelError,
                        onOpenShift = onNavigateToShifts,
                    )
                }

                is AngelPayPaymentState.Cancelled -> {
                    // 🛑 Cuando el POS canceló, la pantalla lo DICE con todas sus letras en vez del
                    // «Pago cancelado» genérico: el cajero tiene que saber que no fue él.
                    CancelledContent(onNavigateBack = onNavigateBack, mensaje = mensajeDelPos)
                }
            }
            }
        }
    }

}

/**
 * 🚪 Task 10 (QA en la Nexgo N86, 17-sep): recoge las salidas que pide el ViewModel
 * ([AngelPayPaymentViewModel.salidaAutomatica]) y ejecuta con CADA una la salida que le pasa la pantalla — la misma de su
 * botón «Regresar». Vive fuera del `@Composable` para poder probarla con el ViewModel real en una prueba de JVM.
 *
 * `Main.immediate` a propósito: el elemento se entrega dentro del `trySend` del ViewModel, sin la ventana en la que
 * desmontar la pantalla cancelaría a este colector con el elemento ya sacado del canal (la terminal volvería a quedarse en
 * el cargando).
 */
internal suspend fun recogerSalidaAutomatica(salidas: Flow<Unit>, salir: () -> Unit) {
    withContext(Dispatchers.Main.immediate) { salidas.collect { salir() } }
}

// ── Shared composables ───────────────────────────────────────────────

@Composable
private fun LoadingContent(
    message: String,
    subtitle: String? = null,
    largeSpinner: Boolean = false,
    // 🔴 Vigilante de autorizacion: NONE por defecto -> el camino feliz no renderiza
    // nada nuevo y queda byte-identico. Ver AuthorizationWatchdog.kt / WatchdogCopy.kt.
    watchdogLevel: AuthWatchdogLevel = AuthWatchdogLevel.NONE,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AvoqadoBrandLoader(
            size = if (largeSpinner) 96.dp else 72.dp,
        )
        Spacer(modifier = Modifier.height(if (largeSpinner) 24.dp else 16.dp))
        Text(
            text = message,
            style = if (largeSpinner) MaterialTheme.typography.titleMedium
            else MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 🔴 Vigilante de autorizacion — banda NO bloqueante bajo el indicador. NUNCA
        // cancela la autorizacion (ver AuthorizationWatchdog.kt): solo avisa. Mismo
        // patron de contraste que el banner ambar de AngelPaySuccessContent/PaymentScreen
        // (statusWarning/statusError al 10% de fondo + borde al 35%, texto SIEMPRE onSurface — full-
        // strength sobre fondo claro quedo en ~1.96:1, subido a 16.17:1). Sin colores nuevos.
        val watchdogText = watchdogMessage(watchdogLevel)
        if (watchdogText != null) {
            Spacer(modifier = Modifier.height(20.dp))
            // Espejo EXACTO de PaymentScreen (riel Blumon): mismo alto, mismo borde, mismo
            // icono por nivel. El cajero no deberia notar en cual terminal esta parado.
            val isUrgent = watchdogLevel == AuthWatchdogLevel.VERY_SLOW
            val watchdogColor = if (isUrgent) {
                MaterialTheme.avoqadoColors.statusError
            } else {
                MaterialTheme.avoqadoColors.statusWarning
            }
            val watchdogShape = RoundedCornerShape(16.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(watchdogShape)
                    .background(watchdogColor.copy(alpha = 0.10f))
                    .border(BorderStroke(1.dp, watchdogColor.copy(alpha = 0.35f)), watchdogShape)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = if (isUrgent) Icons.Default.Warning else Icons.Default.Schedule,
                    contentDescription = null,
                    tint = watchdogColor,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = watchdogText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isUrgent) FontWeight.SemiBold else FontWeight.Medium,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 🔴 El cobro volvió SIN veredicto del procesador: no se sabe si la tarjeta se cobró.
 *
 * Ámbar y no rojo a propósito: rojo se lee como «falló», y lo que hay que comunicar es
 * justo lo contrario — *no se sabe*. Y **sin botón de Reintentar**: la única acción que
 * este estado no puede ofrecer es la que produce el doble cobro.
 *
 * Ventana de confirmación (Task 7): mientras [AngelPayPaymentState.ResultadoIncierto.esperandoAlServidor]
 * se enseña el reloj de la espera; con `puedeDeclarar` el cajero puede decir «El cliente no presentó
 * tarjeta» (un solo toque; PIN de supervisor sólo si el servidor lo exige); pasados los 45 s aparece
 * «Consultar de nuevo». Nunca un «Reintentar».
 */
@Composable
private fun ResultadoInciertoContent(
    state: AngelPayPaymentState.ResultadoIncierto,
    onDeclarar: (pin: String?) -> Unit,
    onConsultarDeNuevo: () -> Unit,
    onGoBack: () -> Unit,
) {
    // El código vive sólo hasta que se manda: al arrancar el POST (`declarando`) y al volver se descarta, así un PIN
    // incorrecto se vuelve a teclear entero; y si el servidor deja de pedirlo, también.
    var pin by remember(state.pidePin, state.declarando) { mutableStateOf("") }
    // `imePadding()` + scroll (fix 1 · Minor #7b): el teclado NumberPassword del PIN no se come el botón de confirmar
    // en los 640 dp de la PAX (clase del defecto P2-1 del 12-sep).
    BoxWithConstraints(modifier = Modifier.fillMaxSize().imePadding()) {
        val minContentHeight = maxHeight
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minContentHeight)
                .padding(32.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.avoqadoColors.statusWarning,
                modifier = Modifier.size(64.dp),
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Cobro sin confirmar",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.avoqadoColors.statusWarning,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            if (state.verificando) {
                Spacer(modifier = Modifier.height(24.dp))
                CircularProgressIndicator()
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Consultando con AngelPay...",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            } else {
                if (state.esperandoAlServidor) {
                    Spacer(modifier = Modifier.height(24.dp))
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Consultando al servidor… ${state.segundos} s",
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
                state.error?.let {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
                if (state.puedeDeclarar) {
                    if (state.pidePin) {
                        AvoqadoTextField(
                            value = pin,
                            onValueChange = { nuevo -> if (nuevo.length <= 8 && nuevo.all { it.isDigit() }) pin = nuevo },
                            label = "Código de supervisor",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            isPassword = true,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { onDeclarar(pin) },
                            enabled = !state.declarando && pin.length in 4..8,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.declarando) "Confirmando…" else "Confirmar con código")
                        }
                    } else {
                        // Apagado y con su texto mientras el POST vuela (fix 1 · Minor #7a): un segundo toque no se traga en silencio.
                        OutlinedButton(onClick = { onDeclarar(null) }, enabled = !state.declarando, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.declarando) "Confirmando…" else "El cliente no presentó tarjeta")
                        }
                    }
                    if (!state.esperandoAlServidor) {
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(onClick = onConsultarDeNuevo, modifier = Modifier.fillMaxWidth()) {
                            Text("Consultar de nuevo")
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
                // Salir sí; volver a cobrar no. La salida existe para que la terminal no
                // quede secuestrada, no para reintentar el cobro por otra puerta.
                TextButton(onClick = onGoBack, modifier = Modifier.fillMaxWidth()) {
                    Text("Salir")
                }
            }
        }
    }
}

@Composable
private fun ErrorContent(
    state: AngelPayPaymentState.Error,
    onRetry: () -> Unit,
    onGoBack: () -> Unit,
    onOpenShift: () -> Unit,
) {
    // 🩹 Same fix as Blumon's PaymentErrorContent — center when short, scroll when the
    // AngelPay SDK error message + up to 3 stacked buttons don't fit the viewport.
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val minContentHeight = maxHeight
        // D22 (N86, 4-nov): con el texto y los botones centrados, el aviso «Sin conexión» que aparece arriba empujaba los botones 60 px
        // y un toque caía en otro. Ahora el texto se centra en el espacio de arriba y los botones van pegados al fondo: el aviso sólo
        // encoge el espacio de arriba. `SpaceBetween` con un primer hijo vacío, porque `weight` no funciona dentro de un scroll.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minContentHeight)
                .padding(32.dp),
        ) {
            Spacer(modifier = Modifier.height(0.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // SDK 1.0.19 ([AngelPayPaymentState.Error.noSeCobro]): el SDK acreditó que el cobro NO salió al banco. No es
                // «Error en el pago» ni un rechazo del banco — el título dice el hecho y el ícono no alarma.
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (state.noSeCobro) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.avoqadoColors.statusError,
                    modifier = Modifier.size(64.dp),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = if (state.noSeCobro) TextosNoSeCobro.TITULO else "Error en el pago",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(modifier = Modifier.fillMaxWidth().padding(top = 24.dp)) {

                if (state.showOpenShiftButton) {
                    Button(
                        onClick = onOpenShift,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Abrir caja")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
            }

            if (state.canRetry) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    // «Intentar de nuevo»: tras un «no se cobró» es un cobro NUEVO (otra referencia), no «reintentar» el mismo.
                    Text(if (state.noSeCobro) TextosNoSeCobro.INTENTAR_DE_NUEVO else "Reintentar")
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            OutlinedButton(
                onClick = onGoBack,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Regresar")
            }
            }
        }
    }
}

@Composable
private fun CancelledContent(onNavigateBack: () -> Unit, mensaje: String? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(32.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(64.dp),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = mensaje ?: "Pago cancelado",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onNavigateBack,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Regresar")
        }
    }
}

/**
 * F-1 fix round 1 (minor finding): defensive fallback ONLY — see the `Queued` branch
 * comment in the main `when` above. If the pre-Scaffold bypass ever regresses, this is
 * what actually shows: a self-contained, working screen (own exit button), not a stuck
 * spinner. Same sizing idiom as [ErrorContent] (scrolls on the small PAX screen instead
 * of clipping the ~150-char message) but success-toned — green check, no red, no retry
 * (retrying here would double-charge).
 */
@Composable
private fun QueuedFallbackContent(
    message: String,
    onGoHome: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val minContentHeight = maxHeight
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minContentHeight)
                .padding(32.dp),
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.avoqadoColors.statusSuccess,
                modifier = Modifier.size(64.dp),
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Cobro procesado",
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onGoHome,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Ir a Inicio")
            }
        }
    }
}

// ── Previews ─────────────────────────────────────────────────────────

@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPayErrorPreview() {
    AvoqadoTheme {
        ErrorContent(
            state = AngelPayPaymentState.Error(
                message = "Debes abrir la caja antes de cobrar",
                canRetry = false,
                showOpenShiftButton = true,
            ),
            onRetry = {},
            onGoBack = {},
            onOpenShift = {},
        )
    }
}

/** SDK 1.0.19 — Pago rápido: el SDK acreditó que el cobro NO salió al banco (PAX A910S / N86: 360×640 dp). */
@Preview(widthDp = 360, heightDp = 640)
@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPayNoSeCobroPagoRapidoPreview() {
    AvoqadoTheme {
        ErrorContent(
            state = AngelPayPaymentState.Error(
                message = TextosNoSeCobro.pagoRapido("U101", "Tiempo de espera agotado"),
                canRetry = true,
                noSeCobro = true,
            ),
            onRetry = {},
            onGoBack = {},
            onOpenShift = {},
        )
    }
}

/** SDK 1.0.19 — cobro del POS: la solicitud ya se cerró; sin «Intentar de nuevo» (la pantalla sale sola). */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun AngelPayNoSeCobroCobroDelPosPreview() {
    AvoqadoTheme {
        ErrorContent(
            state = AngelPayPaymentState.Error(
                message = TextosNoSeCobro.terminalEnCobroDelPos("E618", "Retire la tarjeta del lector e intente de nuevo"),
                canRetry = false,
                noSeCobro = true,
            ),
            onRetry = {},
            onGoBack = {},
            onOpenShift = {},
        )
    }
}

@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPayResultadoInciertoVerificandoPreview() {
    AvoqadoTheme {
        ResultadoInciertoContent(
            state = AngelPayPaymentState.ResultadoIncierto(
                message = "Tiempo de espera agotado\n\nCobro sin confirmar: NO vuelvas a cobrar hasta " +
                    "verificar. Estamos consultando con AngelPay si el pago pasó.",
                verificando = true,
            ),
            onDeclarar = {}, onConsultarDeNuevo = {}, onGoBack = {},
        )
    }
}

/** Cobro iniciado en la terminal (sin solicitud del POS): sin reloj y sin declaración, como antes. */
@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPayResultadoInciertoSinVerificarPreview() {
    AvoqadoTheme {
        ResultadoInciertoContent(
            state = AngelPayPaymentState.ResultadoIncierto(
                message = "No se pudo confirmar si el cobro pasó (sin red).\n\nNO vuelvas a cobrar: " +
                    "revisa Transacciones o pregúntale al supervisor antes de intentarlo otra vez.",
                verificando = false,
            ),
            onDeclarar = {}, onConsultarDeNuevo = {}, onGoBack = {},
        )
    }
}

/** Ventana de confirmación: esperando al servidor, con el botón de declarar (PAX A910S: 360×640 dp). */
@Preview(widthDp = 360, heightDp = 640)
@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPayResultadoInciertoEsperandoAlServidorPreview() {
    AvoqadoTheme {
        ResultadoInciertoContent(
            state = AngelPayPaymentState.ResultadoIncierto(
                message = "Confirmando con el banco si el cobro pasó. Si el cliente NO acercó ninguna tarjeta, celular ni reloj, dilo aquí.",
                verificando = false, esperandoAlServidor = true, segundos = 15, puedeDeclarar = true,
            ),
            onDeclarar = {}, onConsultarDeNuevo = {}, onGoBack = {},
        )
    }
}

/** El POST de la declaración en vuelo: el botón apagado y diciéndolo. */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun AngelPayResultadoInciertoDeclarandoPreview() {
    AvoqadoTheme {
        ResultadoInciertoContent(
            state = AngelPayPaymentState.ResultadoIncierto(
                message = "Confirmando con el banco si el cobro pasó. Si el cliente NO acercó ninguna tarjeta, celular ni reloj, dilo aquí.",
                verificando = false, esperandoAlServidor = true, segundos = 10, puedeDeclarar = true, declarando = true,
            ),
            onDeclarar = {}, onConsultarDeNuevo = {}, onGoBack = {},
        )
    }
}

/** El servidor exigió PIN de supervisor para aceptar la declaración. */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun AngelPayResultadoInciertoPidePinPreview() {
    AvoqadoTheme {
        ResultadoInciertoContent(
            state = AngelPayPaymentState.ResultadoIncierto(
                message = "Confirmando con el banco si el cobro pasó. Si el cliente NO acercó ninguna tarjeta, celular ni reloj, dilo aquí.",
                verificando = false, esperandoAlServidor = true, segundos = 20, puedeDeclarar = true, pidePin = true,
                error = "Ese código no tiene permiso para confirmarlo.",
            ),
            onDeclarar = {}, onConsultarDeNuevo = {}, onGoBack = {},
        )
    }
}

/** Pasados los 45 s sin veredicto: se deja de girar, con «Consultar de nuevo» y la declaración — nunca «Reintentar». */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun AngelPayResultadoInciertoTrasLaEsperaPreview() {
    AvoqadoTheme {
        ResultadoInciertoContent(
            state = AngelPayPaymentState.ResultadoIncierto(
                message = "El servidor todavía no confirma este cobro. Consulta de nuevo o, si no se presentó tarjeta, dilo aquí.",
                verificando = false, esperandoAlServidor = false, segundos = 45, puedeDeclarar = true,
                error = "Sin conexión. Se sigue esperando al servidor.",
            ),
            onDeclarar = {}, onConsultarDeNuevo = {}, onGoBack = {},
        )
    }
}

/** Sin red (founder, 25-sep): el servidor no contestó en toda la ventana. La duda queda en el aviso y la terminal sigue libre. */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun AngelPayResultadoInciertoSinConexionPreview() {
    AvoqadoTheme {
        ResultadoInciertoContent(
            state = AngelPayPaymentState.ResultadoIncierto(
                message = "Sin conexión con Avoqado: este cobro queda sin confirmar y se revisa solo al volver la red. La terminal " +
                    "sigue libre; antes de volver a cobrarle a este cliente, revisa el aviso.",
                verificando = false, esperandoAlServidor = false, segundos = 10, puedeDeclarar = true,
            ),
            onDeclarar = {}, onConsultarDeNuevo = {}, onGoBack = {},
        )
    }
}

@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPayCancelledPreview() {
    AvoqadoTheme {
        CancelledContent(onNavigateBack = {})
    }
}
