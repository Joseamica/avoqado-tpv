package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Intent
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoFullScreenLoading
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoSecondaryButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.remote_command.presentation.LocalPantallaTapada
import com.jaac.avoqado_tpv.features.tables.data.COBRO_CON_LO_DE_ESTA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.data.SALDO_NO_RECUPERADO
import com.jaac.avoqado_tpv.features.tables.data.SIN_CUENTA_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableDiscount
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.RenglonDeLaTarjeta
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderServiceChargeLine
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * `TableCheckoutScreen` (Plan C, Task 8) — la costura hacia el pago. Ver KDoc
 * de [TableCheckoutViewModel] para el contrato completo de EFECTIVO vs
 * TARJETA.
 *
 * Descuentos y cobros por servicio van SIEMPRE como líneas propias, nunca
 * escondidos dentro del total — riesgo explícito del founder: "si lo hace
 * mal o feo puede enojar al cliente". Legible en NEXGO 480×480 y PAX
 * 720×1280 — mismo `Scaffold`+`LazyColumn`+`AvoqadoTopBar` que
 * `TableOrderScreen`.
 *
 * [onProceedToCardPayment] es la ÚNICA salida hacia "Cobrar": este archivo
 * nunca navega ahí directo ni conoce `getPaymentRoute()` — esa traducción
 * vive en `AppNavigation.kt`, el mismo dueño de la costura para
 * `SplitByProductScreen`/`SplitByPersonScreen`.
 *
 * D9 (12-nov): la navegación avisa cómo terminó la entrega con los dos avisos que recibe:
 * `entregado` («Cobrar» ya tiene la solicitud con la propina: la casilla se vacía) o `noSalio`
 * (la terminal no estaba lista: la casilla conserva la propina). Llama EXACTAMENTE uno.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TableCheckoutScreen(
    onNavigateBack: () -> Unit,
    onProceedToCardPayment: (request: CardChargeRequest, entregado: () -> Unit, noSalio: () -> Unit) -> Unit,
    /**
     * hz:80ad6cb1:D2 (dirección A tras Codex c-r7, founder 14-dic): `true` si el sistema de pagos ya está listo. Si no, «Tarjeta» no espera
     * ni revisa la cuenta: avisa y deja que [prepararTerminal] lo prepare en segundo plano; la cajera vuelve a tocar.
     */
    terminalLista: () -> Boolean = { true },
    prepararTerminal: suspend () -> Boolean = { true },
    /**
     * hz:80ad6cb1:D2 (Codex c-r8 #1): `true` cuando «Cobrar» se cerró sin mostrar «Método de Pago» (la PAX no se preparó): la
     * propina que se le entregó vuelve a la casilla. [alAtenderTarjetaNoAbrio] baja la marca.
     */
    tarjetaNoAbrio: Boolean = false,
    alAtenderTarjetaNoAbrio: () -> Unit = {},
    onPaymentFinished: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TableCheckoutViewModel = hiltViewModel(),
) {
    val session by viewModel.tableSession.active.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    // D8 (hz:1d10e3f9:D8): sin «Cobrar», efectivo y tarjeta en gris con la razón, antes de pedir la tarjeta.
    val motivoSinPermiso = com.jaac.avoqado_tpv.features.permissions.presentation.rememberMotivoSinPermisoDeCobrar()
    LaunchedEffect(motivoSinPermiso) { viewModel.ponerPermisoDeCobrar(motivoSinPermiso) }

    // D9 (encargo 49276c): al volver al frente tras entregar una tarjeta (p. ej. «atrás» del sistema desde «Aprobado»),
    // relee la cuenta: esta pantalla sigue viva en la pila y su saldo puede ser el de ANTES de la tarjeta.
    // hz:80ad6cb1:D2 (Codex c-r8 #2): cuántas veces dejó de estar al frente. Un toque de «Tarjeta» sólo sale si la pantalla no se fue
    // mientras se revisaba: al volver, la cajera vuelve a tocar (no se abre «Método de Pago» con un toque de antes).
    val salidasDelFrente = remember { java.util.concurrent.atomic.AtomicInteger() }
    LifecycleResumeEffect(Unit) {
        viewModel.alVolverAlFrente()
        onPauseOrDispose { salidasDelFrente.incrementAndGet() }
    }
    // c-r9 #5: el bloqueo y el mantenimiento remotos tapan la pantalla sin pausarla: cuentan como salir del frente.
    val tapada = LocalPantallaTapada.current
    val tapadaAhora = rememberUpdatedState(tapada)
    LaunchedEffect(tapada) { if (tapada) salidasDelFrente.incrementAndGet() }

    // Fase 1 (2026-08-03) — APPLY_DISCOUNT.
    val availableDiscounts by viewModel.availableDiscounts.collectAsStateWithLifecycle()
    val isLoadingDiscounts by viewModel.isLoadingDiscounts.collectAsStateWithLifecycle()
    val discountsLoadError by viewModel.discountsLoadError.collectAsStateWithLifecycle()
    val isApplyingDiscount by viewModel.isApplyingDiscount.collectAsStateWithLifecycle()
    // Paridad Android 2026-08-06 (`paridad-android-tpv.md`, Hallazgo #4) —
    // "quitar descuento aplicado", SIEMPRE online (ver KDoc de
    // TableCheckoutViewModel.removeDiscount).
    val isRemovingDiscount by viewModel.isRemovingDiscount.collectAsStateWithLifecycle()
    var showDiscountSheet by remember { mutableStateOf(false) }
    var discountTriggered by remember { mutableStateOf(false) }
    LaunchedEffect(isApplyingDiscount) {
        if (discountTriggered && !isApplyingDiscount) {
            showDiscountSheet = false
            discountTriggered = false
        }
    }

    // Fase 3 (2026-08-03) — APPLY_SERVICE_CHARGE.
    val availableServiceCharges by viewModel.availableServiceCharges.collectAsStateWithLifecycle()
    val isLoadingServiceCharges by viewModel.isLoadingServiceCharges.collectAsStateWithLifecycle()
    val serviceChargesLoadError by viewModel.serviceChargesLoadError.collectAsStateWithLifecycle()
    val isApplyingServiceCharge by viewModel.isApplyingServiceCharge.collectAsStateWithLifecycle()
    // Paridad Android 2026-08-06 (`paridad-android-tpv.md`, Hallazgo #4) —
    // "quitar cargo por servicio aplicado", SIEMPRE online (ver KDoc de
    // TableCheckoutViewModel.removeServiceCharge).
    val isRemovingServiceCharge by viewModel.isRemovingServiceCharge.collectAsStateWithLifecycle()
    var showServiceChargeSheet by remember { mutableStateOf(false) }
    var serviceChargeTriggered by remember { mutableStateOf(false) }
    LaunchedEffect(isApplyingServiceCharge) {
        if (serviceChargeTriggered && !isApplyingServiceCharge) {
            showServiceChargeSheet = false
            serviceChargeTriggered = false
        }
    }

    // 🔴 Bug real encontrado EN HARDWARE (PAX A910S, Task 8): un cobro en
    // EFECTIVO que salda la cuenta llama TableSession.clear() (dentro de
    // TableCheckoutViewModel.releaseTable()) mientras ESTA pantalla Y
    // TableOrderScreen siguen montadas en el back stack. Las DOS tienen su
    // propio guard "sesión nula -> onNavigateBack()" en un
    // LaunchedEffect(Unit) — pero SafeNavigationHelper.safePopBackStack
    // debounça 300ms con un timestamp GLOBAL (singleton, no por pantalla):
    // el primer pop (este archivo) gana, el segundo (TableOrderScreen) se
    // descarta en silencio, y como su LaunchedEffect(Unit) ya corrió una vez
    // nunca reintenta — la mesera queda en una pantalla en blanco para
    // siempre. Verificado con uiautomator (Compose tree vacío) + logcat
    // (el pago SÍ se aplicó, "13 mesas cargadas" corrió de fondo, pero
    // ninguna pantalla quedó compuesta).
    //
    // Fix: un salto ATÓMICO y DELIBERADO de vuelta al plano
    // ([onPaymentFinished], un solo popBackStack hasta Tables) que dispara
    // en cuanto [TableCheckoutState.tableReleased] es true — ANTES de que
    // TableSession.clear() siquiera ocurra (ese es async, tras el HTTP de
    // clearTable; tableReleased ya es true de forma síncrona). Para cuando
    // la sesión de verdad se limpia, esta pantalla y TableOrderScreen ya
    // fueron destruidas por el popUpTo — sus guards nunca llegan a competir.
    //
    // 🧾 Cierre de la asimetría EFECTIVO vs TARJETA (este archivo): un cobro
    // en efectivo que SALDA la cuenta pone tableReleased=true en el MISMO
    // tick que arma `state.cashReceipt` (ver TableCheckoutViewModel.payCash).
    // Sin la condición `state.cashReceipt == null` de abajo, el salto atómico
    // de arriba destruiría la pantalla ANTES de que el mesero alcance a ver
    // el recibo — la pantalla de éxito de "Cobrar" nunca tiene ese problema
    // porque el pago con tarjeta se queda en SU PROPIA pantalla hasta que el
    // cajero cierra el recibo. `consumeCashReceipt()` (el botón "Cerrar" del
    // diálogo) vuelve a disparar este efecto, y entonces sí navega.
    LaunchedEffect(state.tableReleased, state.cashReceipt) {
        if (state.tableReleased && state.cashReceipt == null) {
            onPaymentFinished()
        }
    }

    // 🧾 Recibo de EFECTIVO — ver KDoc del LaunchedEffect(tableReleased, cashReceipt)
    // de arriba. Se muestra en TODO cobro (encolado o no); solo cuando
    // [CashReceiptSummary.isSettlingPayment] es true se agrega la invitación a
    // calificar — nunca en un split parcial. Va ANTES del guard «sin sesión»:
    // releaseTable() limpia la sesión con el recibo todavía abierto.
    state.cashReceipt?.let { receipt ->
        CashReceiptDialog(
            receipt = receipt,
            onDismiss = viewModel::consumeCashReceipt,
        )
    }

    val activeSession = session
    if (activeSession == null) {
        // Sesión limpiada por otra vía (p. ej. regresar de tarjeta sin cobrar y
        // salir de la cuenta de encima): salir AL PLANO de un solo salto
        // ([onPaymentFinished]), nunca un paso. Un paso compite con el guard de
        // TableOrderScreen y el antirrebote global de SafeNavigationHelper se
        // traga el segundo: pantalla en blanco (QA N86, 20-oct; Codex r1).
        // 🔴 Con la mesa liberada no navega: el mismo salto espera a que el
        // mesero cierre el recibo (efecto de arriba).
        if (!state.tableReleased) LaunchedEffect(Unit) { onPaymentFinished() }
        return
    }

    // hz:518a5782:D1 «A» (founder, 8-dic): con un cambio de la cuenta en camino, «atrás» no sale de «Cobrar»: dice que espere.
    BackHandler(enabled = true) {
        if (viewModel.puedeSalir()) {
            viewModel.onExit()
            onNavigateBack()
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    // hz:80ad6cb1:D2 (dirección B): «Tarjeta» revisa la cuenta antes de salir; si la pantalla se va mientras, no navega.
    val alcanceDeLaPantalla = rememberCoroutineScope()
    // Una sola preparación del sistema de pagos a la vez, aunque la cajera toque «Tarjeta» varias veces.
    val preparacion = remember { mutableStateOf<Job?>(null) }
    val prepararEnSegundoPlano = {
        if (preparacion.value?.isActive != true) preparacion.value = alcanceDeLaPantalla.launch { prepararTerminal() }
    }
    // c-r8 #1, c-r9 #3: «Método de Pago» no abrió (la PAX no estaba lista): se deshace la entrega y la PAX se prepara sola.
    LaunchedEffect(tarjetaNoAbrio) {
        if (tarjetaNoAbrio) {
            viewModel.cobroConTarjetaNoAbrio()
            alAtenderTarjetaNoAbrio()
            prepararEnSegundoPlano()
        }
    }
    val ciclo = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeNotice()
        }
    }
    LaunchedEffect(state.error) {
        state.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeError()
        }
    }

    // D49 (Codex r2 #2, r3 #1; rediseño por la regla de parada): el toque lleva la FOTO de la pantalla que vio el cajero. El importe y
    // el saldo salen del MISMO estado pintado y la lambda los usa tal cual: leer `state.remaining` al tocar (el delegado ya trae el
    // estado nuevo antes de repintar) emparejaba el importe viejo con el saldo nuevo y dejaba pasar el botón viejo.
    val pantalla = state
    val chargeableAmount = viewModel.chargeableAmount(pantalla)
    val restanteDelBoton = pantalla.remaining
    // hz:d9cc7052:D2 (3b): la foto con que se abrió «Calcular el cambio»; `null` = cerrada.
    var fotoDelCambio by remember { mutableStateOf<TableCheckoutState?>(null) }

    TableCheckoutScreenContent(
        modifier = modifier,
        session = activeSession,
        state = state,
        chargeableAmount = chargeableAmount,
        snackbarHostState = snackbarHostState,
        onNavigateBack = {
            if (viewModel.puedeSalir()) {
                viewModel.onExit()
                onNavigateBack()
            }
        },
        onRetryLoad = viewModel::reintentar,
        onEntendidoAvisoDelCobro = viewModel::consumeAvisoDelCobro,
        onEntendidoDescuentoSinConexion = viewModel::cerrarAvisoDelDescuento,
        onSelectSplitType = viewModel::selectSplitType,
        onCustomAmountChanged = viewModel::setCustomAmountInput,
        onEqualPartsChanged = viewModel::setEqualParts,
        onEqualPartsPayingForChanged = viewModel::setEqualPartsPayingFor,
        onToggleItem = viewModel::toggleItemSelected,
        onTipChanged = viewModel::setTip,
        onPayCash = { viewModel.payCash(chargeableAmount, restanteDeLaPantalla = restanteDelBoton, cuentaDeLaPantalla = pantalla.check) },
        onPayCard = {
            // D9: null = ya hay un cobro en curso, o la cuenta no se pudo confirmar (la pantalla dice por qué); el toque no sale.
            val salidasAlTocar = salidasDelFrente.get()
            alcanceDeLaPantalla.launch {
                val lista = terminalLista()
                if (!lista) prepararEnSegundoPlano()
                viewModel.prepararCobroConTarjeta(chargeableAmount, restanteDeLaPantalla = restanteDelBoton, terminalLista = lista)?.let { request ->
                    // hz:80ad6cb1:D2 (Codex c-r7 #4): el sistema de pagos se cayó mientras se revisaba (una renovación de Blumon): no sale, y lo dice.
                    if (!terminalLista()) {
                        viewModel.sistemaDePagosNoListo()
                        prepararEnSegundoPlano()
                        return@let
                    }
                    // hz:80ad6cb1:D2 (Codex c-r4 #8): si la app se fue al fondo mientras se revisaba, no se abre «Método de Pago» a
                    // escondidas con una revisión que, al volver, puede ser vieja: la cajera vuelve a tocar «Tarjeta».
                    // c-r8 #2: y si salió y volvió antes de terminar la revisión, tampoco: ese toque ya no es de esta vez.
                    if (ciclo.currentState.isAtLeast(Lifecycle.State.RESUMED) && !tapadaAhora.value && salidasDelFrente.get() == salidasAlTocar) {
                        onProceedToCardPayment(request, viewModel::cobroConTarjetaEntregado) {
                            // c-r8 #1: el último candado vio la PAX sin listo (se cayó entre las dos miradas): lo dice, no se calla.
                            if (!terminalLista()) {
                                viewModel.sistemaDePagosNoListo()
                                prepararEnSegundoPlano()
                            } else {
                                viewModel.cobroConTarjetaNoSalio()
                            }
                        }
                    } else {
                        viewModel.cobroConTarjetaNoSalio()
                    }
                }
            }
        },
        onCalcularElCambio = { fotoDelCambio = pantalla },
        onAddDiscountClick = {
            showDiscountSheet = true
            viewModel.loadAvailableDiscounts()
        },
        onAddServiceChargeClick = {
            showServiceChargeSheet = true
            viewModel.loadAvailableServiceCharges()
        },
        isRemovingDiscount = isRemovingDiscount,
        onRemoveDiscount = { discountId -> viewModel.removeDiscount(discountId) },
        isRemovingServiceCharge = isRemovingServiceCharge,
        onRemoveServiceCharge = { chargeId -> viewModel.removeServiceCharge(chargeId) },
    )

    fotoDelCambio?.let { foto ->
        if (laHojaDelCambioSigue(foto, pantalla, chargeableAmount)) {
            CalcularElCambioSheet(
                importe = chargeableAmount,
                propina = pantalla.tipAmount,
                onDismiss = { fotoDelCambio = null },
                onCobrar = { recibido ->
                    fotoDelCambio = null
                    // La MISMA forma de cobrar que «Efectivo»: relee la cuenta y, si cambió, no cobra y lo dice (D49).
                    viewModel.payCash(chargeableAmount, restanteDeLaPantalla = foto.remaining, cuentaDeLaPantalla = foto.check, recibido = recibido)
                },
            )
        } else {
            LaunchedEffect(foto) {
                viewModel.avisarSiCambioLaCuenta(foto.remaining)
                fotoDelCambio = null
            }
        }
    }

    if (showDiscountSheet) {
        DiscountPickerSheet(
            discounts = availableDiscounts,
            isLoading = isLoadingDiscounts,
            loadError = discountsLoadError,
            isApplying = isApplyingDiscount,
            // hz:518a5782:D1: se cierra aunque el descuento siga guardándose (antes «atrás» no hacía nada hasta ~12 s con red lenta).
            onDismiss = {
                showDiscountSheet = false
                discountTriggered = false // Codex r1 #4: el cierre automático es de ESTA hoja, no de una que se abra después
            },
            onSelect = { discountId ->
                discountTriggered = true
                viewModel.applyDiscount(discountId)
            },
        )
    }

    if (showServiceChargeSheet) {
        ServiceChargePickerSheet(
            charges = availableServiceCharges,
            isLoading = isLoadingServiceCharges,
            loadError = serviceChargesLoadError,
            isApplying = isApplyingServiceCharge,
            onDismiss = { // hz:518a5782:D1: igual que la hoja de descuentos
                showServiceChargeSheet = false
                serviceChargeTriggered = false
            },
            onSelect = { serviceChargeId ->
                serviceChargeTriggered = true
                viewModel.applyServiceCharge(serviceChargeId)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TableCheckoutScreenContent(
    modifier: Modifier = Modifier,
    session: TableSession.Active,
    state: TableCheckoutState,
    chargeableAmount: BigDecimal,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onRetryLoad: () -> Unit,
    onEntendidoAvisoDelCobro: () -> Unit = {},
    onEntendidoDescuentoSinConexion: () -> Unit = {},
    onSelectSplitType: (CheckoutSplitType) -> Unit,
    onCustomAmountChanged: (String) -> Unit,
    onEqualPartsChanged: (Int) -> Unit,
    onEqualPartsPayingForChanged: (Int) -> Unit,
    onToggleItem: (String) -> Unit,
    onTipChanged: (BigDecimal) -> Unit,
    onPayCash: () -> Unit,
    onPayCard: () -> Unit,
    onCalcularElCambio: () -> Unit = {},
    onAddDiscountClick: () -> Unit = {},
    onAddServiceChargeClick: () -> Unit = {},
    isRemovingDiscount: Boolean = false,
    onRemoveDiscount: (String) -> Unit = {},
    isRemovingServiceCharge: Boolean = false,
    onRemoveServiceCharge: (String) -> Unit = {},
) {
    val check = state.check

    Scaffold(
        modifier = modifier,
        topBar = {
            AvoqadoTopBar(
                title = "Cobrar · ${session.label}",
                // D86: sin cuenta ni saldo seguro no se enseña un «Restante $0.00» que no es cierto.
                subtitle = subtituloDelCobro(state),
                onNavigationClick = onNavigateBack,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            CheckoutBottomBar(
                chargeableAmount = chargeableAmount,
                state = state,
                onPayCash = onPayCash,
                onPayCard = onPayCard,
                onCalcularElCambio = onCalcularElCambio,
                onRetryLoad = onRetryLoad,
                onEntendidoAvisoDelCobro = onEntendidoAvisoDelCobro,
                onEntendidoDescuentoSinConexion = onEntendidoDescuentoSinConexion,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        when {
            state.isLoading && check == null && !state.isProvisional -> {
                AvoqadoFullScreenLoading(message = "Cargando cuenta…", modifier = Modifier.padding(padding))
            }

            check == null && state.errorMessage != null -> {
                Column(
                    modifier = Modifier
                        .padding(padding)
                        .fillMaxSize()
                        .padding(Spacing.Space4),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(text = state.errorMessage, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(Spacing.Space3))
                    AvoqadoButton(text = "Reintentar", onClick = onRetryLoad)
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .padding(padding)
                        .fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = Spacing.Space4, vertical = Spacing.Space3),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Space4),
                ) {
                    item(key = "summary") {
                        CheckSummaryCard(
                            check = check,
                            remaining = state.remaining,
                            sinCuenta = state.avisoSinRed ?: state.efectivoBloqueadoPor ?: SIN_CUENTA_SIN_RED,
                            // D92: con un cobro en curso, «Quitar» espera (el cobro ya salió con el importe de antes).
                            isRemovingDiscount = isRemovingDiscount || state.isProcessingCash || state.isHandingOffToCard,
                            onRemoveDiscount = onRemoveDiscount,
                            isRemovingServiceCharge = isRemovingServiceCharge || state.isProcessingCash || state.isHandingOffToCard,
                            onRemoveServiceCharge = onRemoveServiceCharge,
                            porConfirmar = state.efectivoPorConfirmar,
                        )
                    }

                    // "Descuento" (Fase 1, APPLY_DISCOUNT) — solo con el cheque YA
                    // cargado (el catálogo se lee del server, no hay versión
                    // offline de "qué descuentos aplican"). No se condiciona a
                    // `state.isOnline`: si cae la red justo después de abrir el
                    // sheet, `DiscountPickerSheet` simplemente se queda cargando
                    // y el error real (si lo hay) sale por el snackbar compartido.
                    if (check != null) {
                        item(key = "add-discount") {
                            AvoqadoSecondaryButton(
                                text = "+ Agregar descuento",
                                onClick = onAddDiscountClick,
                                fullWidth = true,
                            )
                        }
                        // "Cargo por servicio" (Fase 3, APPLY_SERVICE_CHARGE) — mismo
                        // criterio que el descuento de arriba: solo con el cheque YA
                        // cargado (el catálogo se lee del server). Manual override del
                        // auto-apply por comensales, así que vive junto al descuento —
                        // ambos afectan el TOTAL antes de cobrar.
                        item(key = "add-service-charge") {
                            AvoqadoSecondaryButton(
                                text = "+ Agregar cargo por servicio",
                                onClick = onAddServiceChargeClick,
                                fullWidth = true,
                            )
                        }
                    }

                    // hz:f0b1dac7:D1 (Codex r3 #4): lo que se va a cerrar se ve aquí; si la cuenta cambió, aquí se revisa.
                    val regalados = check?.items.orEmpty()
                    if (state.cierraEnCero) {
                        items(regalados, key = { "regalado-${it.id}" }) { item -> ProductoRegalado(item) }
                    }

                    // hz:f0b1dac7:D1 (Codex r2 #4): una cuenta en $0.00 se cierra entera; no hay nada que dividir.
                    if (!state.cierraEnCero) {
                        item(key = "split-header") {
                            Text(
                                text = "Cómo dividir el cobro",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        item(key = "split-chips") {
                            SplitTypeChips(
                                selected = state.splitType,
                                itemsAvailable = !check?.items.isNullOrEmpty(),
                                onSelect = onSelectSplitType,
                            )
                        }

                        when (state.splitType) {
                            CheckoutSplitType.CUSTOMAMOUNT -> item(key = "custom-amount") {
                                OutlinedTextField(
                                    value = state.customAmountInput,
                                    onValueChange = onCustomAmountChanged,
                                    label = { Text("Monto a cobrar") },
                                    prefix = { Text("$") },
                                    singleLine = true,
                                    // hz:80ad6cb1:D2: más de dos decimales no se cobra; se dice aquí, no en silencio.
                                    isError = !montoConCentavos(state.customAmountInput),
                                    supportingText = if (montoConCentavos(state.customAmountInput)) {
                                        null
                                    } else {
                                        { Text("Usa pesos con hasta dos decimales, por ejemplo 12.50") }
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            CheckoutSplitType.EQUALPARTS -> item(key = "equal-parts") {
                                EqualPartsPicker(
                                    parts = state.equalParts,
                                    payingFor = state.equalPartsPayingFor,
                                    faltan = state.faltanPartes,
                                    perPart = state.remaining.divide(BigDecimal(state.equalParts), 2, RoundingMode.UP),
                                    enabled = !state.isProcessingCash && !state.isHandingOffToCard,
                                    onPartsChanged = onEqualPartsChanged,
                                    onPayingForChanged = onEqualPartsPayingForChanged,
                                )
                            }

                            CheckoutSplitType.PERPRODUCT -> {
                                val currentCheck = check
                                if (currentCheck != null) {
                                    val payableItems = currentCheck.items.filter { it.id !in currentCheck.paidItemIds }
                                    // hz:2c97a6ba:D1: lo que de verdad paga cada producto, no su precio de lista.
                                    val precios = payableItems.associate { it.id to state.importePorProducto(setOf(it.id)) }
                                    if (payableItems.any { !it.isCortesia && precios[it.id]?.compareTo(it.total) != 0 }) {
                                        item(key = "precios-con-descuento") {
                                            Text(
                                                text = "Cada precio ya trae su parte de los descuentos y cargos de la cuenta.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    items(payableItems, key = { "split-item-${it.id}" }) { item ->
                                        SelectableItemRow(
                                            item = item,
                                            precio = precios[item.id] ?: item.total,
                                            selected = item.id in state.selectedItemIds,
                                            onToggle = { onToggleItem(item.id) },
                                        )
                                    }
                                }
                            }

                            CheckoutSplitType.FULLPAYMENT -> Unit
                        }
                    }

                    // hz:f0b1dac7:D1: el cierre en $0.00 no lleva propina (con ella sería un cobro): no se ofrece.
                    if (!state.cierraEnCero) item(key = "tip") {
                        OutlinedTextField(
                            value = if (state.tipAmount == BigDecimal.ZERO) "" else state.tipAmount.toPlainString(),
                            onValueChange = { text -> onTipChanged(text.toBigDecimalOrNull() ?: BigDecimal.ZERO) },
                            label = { Text("Propina (opcional)") },
                            prefix = { Text("$") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (!state.isOnline && !state.cierraEnCero) {
                        item(key = "offline-banner") {
                            OfflineCardNotice(reason = state.cardPaymentDisabledReason)
                        }
                    }
                }
            }
        }
    }
}

/** hz:80ad6cb1:D2: lo que se va a quitar de la cuenta, por su id, esperando el «Quitar» de la confirmación. */
internal data class PorQuitar(val id: String, val esCargo: Boolean)

internal data class PreguntaDeQuitar(val titulo: String, val renglon: String)

/**
 * hz:80ad6cb1:D2 (Codex r1 #1): la pregunta enseña el renglón VIGENTE de la cuenta (si se releyó mientras estaba abierta, su importe
 * nuevo). `null` = ese renglón ya no está o ya no se puede quitar: la pregunta se cierra sin quitar nada.
 */
internal fun preguntaDeQuitar(pendiente: PorQuitar, check: OrderDetail?): PreguntaDeQuitar? = when {
    check == null -> null
    pendiente.esCargo -> check.serviceCharges.firstOrNull { it.id == pendiente.id && !it.isAutomatic }?.let {
        val importe = renglonDelServidor(check, "CARGO", it.id)?.importe ?: it.amount
        PreguntaDeQuitar("¿Quitar el cargo?", "${it.name.ifBlank { "Cobro por servicio" }} · ${moneyDisplay(importe)}")
    }
    else -> check.orderDiscounts.firstOrNull { it.id == pendiente.id && quitarDeLaRebaja(it, quitandoOtra = false).activo }?.let {
        // hz:80ad6cb1:D2 (paso B): lo que ese descuento de verdad rebaja hoy (una cortesía sobre un fijo rebaja menos que su importe).
        val importe = renglonDelServidor(check, "DESCUENTO", it.id)?.importe ?: -it.amount
        PreguntaDeQuitar("¿Quitar el descuento?", "${it.name.ifBlank { "Descuento" }} · ${moneyDisplay(importe)}")
    }
}

/** hz:80ad6cb1:D2 (paso B): el renglón de la tarjeta del SERVIDOR de esa fila (descuento o cargo), si la cuenta trae tarjeta. */
internal fun renglonDelServidor(check: OrderDetail, tipo: String, id: String): RenglonDeLaTarjeta? =
    check.tarjeta?.renglones?.firstOrNull { it.tipo == tipo && it.id == id }

/**
 * hz:80ad6cb1:D2 (paso B): ¿la tarjeta enseña «Restante»? Sólo cuando dice otra cosa que el Total: hubo un abono, un cobro en curso,
 * efectivo por confirmar, o el SERVIDOR dice que falta otra cosa.
 */
internal fun muestraRestante(check: OrderDetail, remaining: BigDecimal, porConfirmar: BigDecimal): Boolean {
    val tarjeta = check.tarjeta ?: return restanteDistintoDelTotal(check, remaining) || porConfirmar.signum() > 0
    return tarjeta.pagado.signum() > 0 || tarjeta.enCurso.signum() > 0 || porConfirmar.signum() > 0 || remaining.compareTo(tarjeta.total) != 0
}

/**
 * El desglose de la cuenta. «Cobrar» lo enseña con «Quitar»; «Ver cuenta» (hz:80ad6cb1:D2) lo enseña igual pero sin botones
 * ([conQuitar] = false), para que el mesero vea el descuento antes de cobrar.
 */
@Composable
internal fun CheckSummaryCard(
    check: OrderDetail?,
    remaining: BigDecimal,
    /** D86: qué decir cuando no hay cheque del SERVIDOR (mesa abierta sin red aquí, o sin red y sin cuenta leída). */
    sinCuenta: String = SIN_CUENTA_SIN_RED,
    isRemovingDiscount: Boolean = false,
    onRemoveDiscount: (String) -> Unit = {},
    isRemovingServiceCharge: Boolean = false,
    onRemoveServiceCharge: (String) -> Unit = {},
    conQuitar: Boolean = true,
    /** hz:80ad6cb1:D2 (paso B): efectivo de esta terminal que la cuenta todavía no cuenta; [remaining] ya viene sin él. */
    porConfirmar: BigDecimal = BigDecimal.ZERO,
) {
    // D15: la razón de una rebaja fija, al tocar su fila. Sólo explica: no manda a cancelar, cobrar ni reembolsar.
    var razonDeRebajaFija by remember { mutableStateOf<String?>(null) }
    razonDeRebajaFija?.let { razon ->
        AlertDialog(
            onDismissRequest = { razonDeRebajaFija = null },
            title = { Text("Rebaja fija") },
            text = { Text(razon) },
            confirmButton = { TextButton(onClick = { razonDeRebajaFija = null }) { Text("Entendido") } },
        )
    }
    // hz:80ad6cb1:D2: «Quitar» sube lo que paga el cliente; un toque de más no lo quita sin preguntar.
    var porQuitar by remember { mutableStateOf<PorQuitar?>(null) }
    porQuitar?.let { pendiente ->
        val pregunta = preguntaDeQuitar(pendiente, check)
        LaunchedEffect(pregunta == null) { if (pregunta == null) porQuitar = null }
        if (pregunta != null) {
            // D92: con un cobro en curso (o quitando otro), el «Quitar» de la pregunta también espera.
            val ocupado = if (pendiente.esCargo) isRemovingServiceCharge else isRemovingDiscount
            AlertDialog(
                onDismissRequest = { porQuitar = null },
                title = { Text(pregunta.titulo) },
                text = { Text(pregunta.renglon) },
                confirmButton = {
                    TextButton(enabled = !ocupado, onClick = {
                        porQuitar = null
                        if (pendiente.esCargo) onRemoveServiceCharge(pendiente.id) else onRemoveDiscount(pendiente.id)
                    }) { Text("Quitar") }
                },
                dismissButton = { TextButton(onClick = { porQuitar = null }) { Text("Cancelar") } },
            )
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(Spacing.Space4)) {
            if (check == null) {
                // D86: antes decía «abierta local» aunque la mesa fuera del SERVIDOR. Ahora dice lo que de verdad pasa.
                Text(
                    text = sinCuenta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (sinCuenta == COBRO_CON_LO_DE_ESTA_TERMINAL) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.Space2))
                    SummaryRow(label = "Restante", amount = remaining, emphasized = true)
                }
                return@Column
            }

            // hz:80ad6cb1:D2 (paso B): con la tarjeta del SERVIDOR, cada renglón dice lo que de verdad rebaja o suma y la tarjeta suma
            // siempre. Sin ella (SERVIDOR viejo, otro sistema, filas que no cuadran), la de antes.
            val delServidor = check.tarjeta
            if (delServidor != null) {
                if (!delServidor.desglose) {
                    // Codex b-r3 #4: nunca un renglón que no cuadra (un cargo de $15 junto a un Total de $0.00 tras anular todo).
                    Text(
                        text = DESGLOSE_NO_DISPONIBLE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                delServidor.renglones.forEach { renglon ->
                    val descuento = renglon.id?.takeIf { renglon.tipo == "DESCUENTO" }?.let { id -> check.orderDiscounts.firstOrNull { it.id == id } }
                    val cargo = renglon.id?.takeIf { renglon.tipo == "CARGO" }?.let { id -> check.serviceCharges.firstOrNull { it.id == id } }
                    if (descuento != null) {
                        val quitar = quitarDeLaRebaja(descuento, quitandoOtra = isRemovingDiscount).takeIf { conQuitar } ?: SIN_QUITAR
                        SummaryRow(
                            label = renglon.etiqueta,
                            amount = renglon.importe,
                            color = MaterialTheme.avoqadoColors.statusSuccess,
                            onRemove = if (quitar.ensenaQuitar) {
                                { porQuitar = PorQuitar(descuento.id, esCargo = false) }
                            } else {
                                null
                            },
                            removeEnabled = quitar.activo,
                            nota = quitar.nota,
                            onClickFila = quitar.razon?.let { razon -> { razonDeRebajaFija = razon } },
                        )
                    } else {
                        SummaryRow(
                            label = renglon.etiqueta,
                            amount = renglon.importe,
                            color = if (renglon.tipo == "DESCUENTO") MaterialTheme.avoqadoColors.statusSuccess else null,
                            onRemove = if (conQuitar && cargo != null && !cargo.isAutomatic) {
                                { porQuitar = PorQuitar(cargo.id, esCargo = true) }
                            } else {
                                null
                            },
                            removeEnabled = !isRemovingServiceCharge,
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.Space2))
                SummaryRow(label = "Total", amount = delServidor.total, emphasized = true)
                if (delServidor.pagado.signum() > 0) {
                    SummaryRow(label = "Ya pagado", amount = -delServidor.pagado, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (delServidor.enCurso.signum() > 0) {
                    SummaryRow(label = "Cobro en curso", amount = -delServidor.enCurso, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FinDeLaTarjeta(check, remaining, porConfirmar)
                return@Column
            }

            SummaryRow(label = "Subtotal", amount = check.subtotal)

            // "Quitar" (paridad Android 2026-08-06, Hallazgo #4) solo sobre
            // líneas con `id` real — el fallback agregado de abajo
            // (discountAmount sin desglose) no tiene un orderDiscountId
            // contra el cual llamar DELETE, así que no ofrece el control.
            check.orderDiscounts.forEach { discount ->
                // D15: la rebaja fija del cobro de vales enseña su «Quitar» en gris con su nota; al tocar la fila, la razón.
                val quitar = quitarDeLaRebaja(discount, quitandoOtra = isRemovingDiscount).takeIf { conQuitar } ?: SIN_QUITAR
                val nombre = discount.name.ifBlank { "Descuento" }
                SummaryRow(
                    label = nombre,
                    amount = -discount.amount,
                    color = MaterialTheme.avoqadoColors.statusSuccess,
                    onRemove = if (quitar.ensenaQuitar) {
                        { porQuitar = PorQuitar(discount.id, esCargo = false) }
                    } else {
                        null
                    },
                    removeEnabled = quitar.activo,
                    nota = quitar.nota,
                    onClickFila = quitar.razon?.let { razon -> { razonDeRebajaFija = razon } },
                )
            }
            if (check.orderDiscounts.isEmpty() && check.discountAmount > BigDecimal.ZERO) {
                SummaryRow(label = "Descuentos", amount = -check.discountAmount, color = MaterialTheme.avoqadoColors.statusSuccess)
            }

            // "Quitar" (paridad Android 2026-08-06, Hallazgo #4) — mismo
            // criterio que los descuentos arriba: solo sobre líneas con `id`
            // real. Un cargo AUTOMÁTICO (`isAutomatic`, puesto por la regla de
            // comensales) no ofrece el control — quitarlo a mano solo
            // reaparecería en el próximo `syncAutomaticServiceCharges` del
            // server mientras los comensales sigan calificando; Android
            // (`ServiceChargesDialog`) tiene la misma restricción.
            check.serviceCharges.forEach { charge ->
                val nombre = charge.name.ifBlank { "Cobro por servicio" }
                SummaryRow(
                    label = nombre,
                    amount = charge.amount,
                    onRemove = if (conQuitar && charge.id.isNotBlank() && !charge.isAutomatic) {
                        { porQuitar = PorQuitar(charge.id, esCargo = true) }
                    } else {
                        null
                    },
                    removeEnabled = !isRemovingServiceCharge,
                )
            }
            if (check.serviceCharges.isEmpty() && check.serviceChargeAmount > BigDecimal.ZERO) {
                SummaryRow(label = "Cobros por servicio", amount = check.serviceChargeAmount)
            }

            val pago = desgloseDelPago(check, remaining)
            pago.propina?.let { SummaryRow(label = "Propina", amount = it) }

            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.Space2))
            SummaryRow(label = "Total", amount = check.total, emphasized = true)

            pago.yaPagado?.let {
                SummaryRow(label = "Ya pagado", amount = -it, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            FinDeLaTarjeta(check, remaining, porConfirmar)
        }
    }
}

/**
 * hz:80ad6cb1:D2: el final de la tarjeta. «Efectivo por confirmar» = el efectivo de esta terminal que la cuenta todavía no cuenta (sigue
 * en la cola o acaba de subir); el total una sola vez y «Restante» sólo cuando dice otra cosa ([muestraRestante]).
 */
@Composable
private fun FinDeLaTarjeta(check: OrderDetail, remaining: BigDecimal, porConfirmar: BigDecimal) {
    if (porConfirmar.signum() > 0) {
        SummaryRow(label = "Efectivo por confirmar", amount = -porConfirmar, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (muestraRestante(check, remaining, porConfirmar)) {
        HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.Space2))
        SummaryRow(label = "Restante", amount = remaining, emphasized = true)
    }
}

private val SIN_QUITAR = QuitarDeLaRebaja(ensenaQuitar = false, activo = false)

internal const val DESGLOSE_NO_DISPONIBLE = "El detalle de esta cuenta no está disponible; el total sí."

internal data class DesgloseDelPago(val propina: BigDecimal?, val yaPagado: BigDecimal?)

/**
 * hz:80ad6cb1:D2 (Codex r1 #3 y r2 #2): que la tarjeta sume. El SERVIDOR mete la propina de un abono al Total, pero la ronda siguiente
 * recalcula el Total sin ella y la deja en `tipAmount`. Por eso «Propina» sale sólo si el Total la trae (Subtotal − descuentos + cargos +
 * propina = Total), y «Ya pagado» no pasa de lo que el abono cubrió de esta cuenta (Total − Restante): la propina no es cuenta.
 * Ej.: $50 + abono $25 con $10 de propina → Total $60, Propina $10, Ya pagado $35, Restante $25. Luego otra ronda de $25 → Total $75
 * (sin propina), Ya pagado $25, Restante $50.
 */
internal fun desgloseDelPago(check: OrderDetail, remaining: BigDecimal): DesgloseDelPago {
    val tip = check.tipAmount
    val totalConPropina = tip.signum() > 0 &&
        (check.subtotal - check.discountAmount + check.serviceChargeAmount + tip).compareTo(check.total) == 0
    val yaPagado = check.paidAmount.takeIf { it.signum() > 0 }
        ?.min((check.total - remaining).max(BigDecimal.ZERO))
        ?.takeIf { it.signum() > 0 }
    return DesgloseDelPago(propina = tip.takeIf { totalConPropina }, yaPagado = yaPagado)
}

/** hz:80ad6cb1:D2: «Restante» repite el Total salvo que haya un abono (o el SERVIDOR diga que falta otra cosa). */
internal fun restanteDistintoDelTotal(check: OrderDetail, remaining: BigDecimal): Boolean =
    check.paidAmount.signum() > 0 || remaining.compareTo(check.total) != 0

@Composable
private fun SummaryRow(
    label: String,
    amount: BigDecimal,
    emphasized: Boolean = false,
    color: androidx.compose.ui.graphics.Color? = null,
    /** No-null = fila removible (ej. un descuento aplicado); dispara [onRemoveDiscount]. */
    onRemove: (() -> Unit)? = null,
    removeEnabled: Boolean = true,
    /** D15: texto corto debajo de la etiqueta (p. ej. «Fija: viene del cobro de vales»). */
    nota: String? = null,
    /** D15: tocar la fila (p. ej. para explicar por qué su «Quitar» está en gris). */
    onClickFila: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClickFila != null) Modifier.clickable(onClickLabel = "Ver por qué está fija", onClick = onClickFila) else Modifier)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = if (emphasized) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Normal,
                color = color ?: MaterialTheme.colorScheme.onSurface,
            )
            if (nota != null) {
                Text(
                    text = nota,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // hz:80ad6cb1:D2: antes un «−» rojo de 20 dp pegado al nombre (fácil de errar); ahora la palabra, con su confirmación.
        if (onRemove != null) {
            TextButton(onClick = onRemove, enabled = removeEnabled) {
                Text("Quitar", style = MaterialTheme.typography.labelLarge)
            }
        }
        Text(
            text = moneyDisplay(amount),
            style = if (emphasized) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Normal,
            color = color ?: MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun SplitTypeChips(
    selected: CheckoutSplitType,
    itemsAvailable: Boolean,
    onSelect: (CheckoutSplitType) -> Unit,
) {
    // 🔴 Bug real encontrado EN HARDWARE (PAX A910S, Task 8): con 4 chips en
    // una Row sin scroll, "Partes iguales"/"Por artículo" quedaban fuera del
    // ancho visible — NUNCA alcanzables, ni con scroll vertical (el Row no es
    // parte del eje que se desplaza). Confirmado con uiautomator: el último
    // chip visible ("Monto personalizado") terminaba en x=640 de 720dp de
    // ancho, sin espacio para uno más. Horizontal scroll propio, igual
    // patrón que un carrusel de categorías.
    val tipos = CheckoutSplitType.entries.filter { it != CheckoutSplitType.PERPRODUCT || itemsAvailable }
    val lista = rememberLazyListState()
    // hz:d0449812:D1 (PAX): la pantalla también elige sola (vuelve en «Partes iguales», acaba en «Cuenta completa»): sin esto, el elegido
    // quedaba fuera de la vista y parecía que no había ninguno.
    LaunchedEffect(selected, tipos.size) {
        val elegido = tipos.indexOf(selected)
        val visible = lista.layoutInfo.visibleItemsInfo.any {
            it.index == elegido && it.offset >= 0 && it.offset + it.size <= lista.layoutInfo.viewportEndOffset
        }
        if (elegido >= 0 && !visible) lista.animateScrollToItem(elegido)
    }
    LazyRow(
        state = lista,
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Space2),
    ) {
        items(tipos) { type ->
            FilterChip(
                selected = selected == type,
                onClick = { onSelect(type) },
                label = { Text(type.label) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        }
    }
}

@Composable
private fun EqualPartsPicker(
    parts: Int,
    payingFor: Int,
    /** hz:d0449812:D1: [parts] son las personas que faltan por pagar, no todas las de la mesa. */
    faltan: Boolean,
    perPart: BigDecimal,
    /** Con un cobro saliendo, las personas no se cambian. */
    enabled: Boolean,
    onPartsChanged: (Int) -> Unit,
    onPayingForChanged: (Int) -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(modifier = Modifier.padding(Spacing.Space4)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (faltan) "Faltan por pagar" else "Dividir entre", style = MaterialTheme.typography.bodyMedium)
                Stepper(
                    value = parts,
                    enabled = enabled,
                    onDecrement = { onPartsChanged(parts - 1) },
                    onIncrement = { onPartsChanged(parts + 1) },
                )
            }
            Spacer(Modifier.height(Spacing.Space2))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Cobrando", style = MaterialTheme.typography.bodyMedium)
                Stepper(
                    value = payingFor,
                    enabled = enabled,
                    onDecrement = { onPayingForChanged(payingFor - 1) },
                    onIncrement = { onPayingForChanged(payingFor + 1) },
                )
            }
            Spacer(Modifier.height(Spacing.Space2))
            Text(
                text = "${moneyDisplay(perPart)} por parte",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Stepper(value: Int, enabled: Boolean, onDecrement: () -> Unit, onIncrement: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Space3)) {
        FilledIconButton(
            onClick = onDecrement,
            enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Menos")
        }
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = Spacing.Space2),
        )
        FilledIconButton(
            onClick = onIncrement,
            enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Más")
        }
    }
}

@Composable
internal fun SelectableItemRow(item: OrderDetailItem, precio: BigDecimal, selected: Boolean, onToggle: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.Space3, vertical = Spacing.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // hz:97eaf58b:D2: lo regalado se ve (el cliente lo busca en su cuenta), en $0.00 y sin casilla: nadie lo paga.
            if (item.isCortesia) Spacer(Modifier.size(48.dp)) else Checkbox(checked = selected, onCheckedChange = { onToggle() })
            Column(Modifier.weight(1f)) {
                Text(
                    text = "${item.quantity}× ${item.productName ?: "Producto"}",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.isCortesia) {
                    Text("Cortesía", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.avoqadoColors.statusInfo)
                }
            }
            Text(
                text = moneyDisplay(if (item.isCortesia) BigDecimal.ZERO else precio),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            if (item.isCortesia) Spacer(Modifier.width(Spacing.Space2 + 20.dp)) else Icon(
                imageVector = if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = Spacing.Space2).size(20.dp),
            )
        }
    }
}

/** hz:f0b1dac7:D1: un renglón de la cuenta regalada, sólo para verlo antes de cerrar. */
@Composable
private fun ProductoRegalado(item: OrderDetailItem) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${item.quantity}× ${item.productName ?: "Producto"}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(text = moneyDisplay(item.total), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun OfflineCardNotice(reason: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.avoqadoColors.offlineOrange.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            .padding(Spacing.Space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.WifiOff, contentDescription = null, tint = MaterialTheme.avoqadoColors.offlineOrange, modifier = Modifier.size(18.dp))
        Spacer(Modifier.padding(start = Spacing.Space2))
        Text(
            text = "Tarjeta no disponible — ${reason ?: "necesita conexión"}. La cuenta se queda abierta.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Lo que dice arriba «Cobrar mesa». D86: sin cuenta ni saldo seguro no se enseña un «Restante $0.00» que no es cierto. */
internal fun subtituloDelCobro(state: TableCheckoutState): String? = when {
    // hz:d9cc7052:D2 (N86, 16-dic): mientras carga decía «sin conexión» con internet bueno.
    state.check == null && state.isLoading && !state.isProvisional -> "Cargando…"
    state.check == null && state.efectivoBloqueadoPor != null -> "Restante: sin conexión"
    // hz:80ad6cb1:D2 (Codex r1 #4): sin abono, el Total de la tarjeta ya lo dice: no se repite arriba.
    state.check != null && !restanteDistintoDelTotal(state.check, state.remaining) -> null
    else -> "Restante ${moneyDisplay(state.remaining)}"
}

/** hz:d9cc7052:D2 (3b): «Efectivo» se puede tocar (sin contar un cobro en curso): ahí también se ofrece «Calcular el cambio». */
internal fun efectivoDisponible(state: TableCheckoutState, chargeableAmount: BigDecimal): Boolean =
    // EFECTIVO + "por artículo" no existe hoy — PAY_CASH no acepta paidProductsId (ver KDoc de TablesRepository.payCash).
    // Hueco de producto documentado, no un olvido.
    state.splitType != CheckoutSplitType.PERPRODUCT && chargeableAmount > BigDecimal.ZERO && state.efectivoBloqueadoPor == null

/**
 * hz:d9cc7052:D2 (3b): la hoja del cambio hace su cuenta con la [foto] de la pantalla con que se abrió. Si otra caja cambia lo que falta,
 * o el efectivo deja de poderse, se cierra: un cambio calculado con el importe viejo no se entrega.
 */
internal fun laHojaDelCambioSigue(foto: TableCheckoutState, ahora: TableCheckoutState, importe: BigDecimal): Boolean =
    efectivoDisponible(ahora, importe) && foto.remaining.compareTo(ahora.remaining) == 0 && foto.tipAmount.compareTo(ahora.tipAmount) == 0

/** hz:d9cc7052:D2 (3b): lo que el mesero entrega de cambio; `null` = cobró el efectivo exacto (no usó «Calcular el cambio»). */
internal fun lineaDelCambio(receipt: CashReceiptSummary): String? = receipt.recibido?.let { recibido ->
    val cambio = recibido - totalEnEfectivo(receipt.amount, receipt.tipAmount)
    "Recibió ${moneyDisplay(recibido)} · " + if (cambio.signum() > 0) "Cambio ${moneyDisplay(cambio)}" else "Sin cambio"
}

/** hz:f0b1dac7:D1: el mismo texto que ANDROID (`CobroDeCuentaScreen.TEXTO_CERRAR_EN_CERO`). */
internal const val TEXTO_CERRAR_EN_CERO = "Cerrar cuenta (\$0.00)"

/**
 * Monto que enseña el botón de Efectivo; `null` = sólo «Efectivo».
 * D2 (PAX, 16-nov): sin la cuenta leída y con el efectivo en gris, el monto es el TOTAL del plano con que arranca la sesión
 * (salía «$118.00» con $78 por pagar): no se enseña, igual que el subtítulo dice «Restante: sin conexión».
 */
internal fun montoDelBotonEfectivo(
    state: TableCheckoutState,
    chargeableAmount: BigDecimal,
    cashSupportsThisSplit: Boolean,
): BigDecimal? = chargeableAmount.takeIf { cashSupportsThisSplit && !(state.check == null && state.efectivoBloqueadoPor != null) }

/**
 * hz:f0b1dac7:D1 (Codex r3 #3): sin red, el pie ya dice «ciérrala cuando vuelva la conexión»; el aviso de que la red falló a medio
 * cierre no se enseña encima (eran dos avisos a la vez). Reintentar más tarde es seguro: el cierre lleva la misma llave.
 */
internal fun avisoDelCobroVisible(state: TableCheckoutState): String? = state.avisoDelCobro?.takeUnless {
    // hz:d9cc7052:D2: «Mesa de X…» ya lo dice la razón de los botones apagados.
    it == state.mesaDeOtro ||
    state.cierraEnCero && state.cierreEnCeroEsperaPor != null &&
        // Codex r4 #4: tampoco una copia del mismo aviso sin red (si la red se cae entre el toque y la relectura).
        (it == CIERRE_SIN_CONFIRMAR || it == TablesRepository.CIERRE_SIN_RESPUESTA || it == CUENTA_EN_CERO_SIN_RED)
}

/** Lo que el pie enseña arriba de los botones: el [aviso] (con «Reintentar» si [puedeReintentar]) y la [razonDeLaTarjeta]. */
internal data class AvisosDelPie(
    val aviso: String?,
    val puedeReintentar: Boolean,
    val razonDeLaTarjeta: String?,
)

/**
 * Una sola razón a la vez. Primero D9 (encargo 49276c): tras entregar una tarjeta, los dos botones esperan a releer la
 * cuenta. Si no, la de D86/D92 (sin cuenta leída, algo propio sin subir, un cambio por confirmar).
 */
internal fun avisosDelPie(state: TableCheckoutState, cardSupportsThisSplit: Boolean): AvisosDelPie {
    val avisoDeLaTarjeta = state.avisoDeSaldoPorConfirmar
    val aviso = avisoDeLaTarjeta ?: state.efectivoBloqueadoPor?.takeIf { !state.isLoading }
        // hz:f0b1dac7:D1: el cierre en $0.00 espera a la red, como en ANDROID.
        ?: state.cierreEnCeroEsperaPor?.takeIf { state.cierraEnCero }
        ?: state.yaNoSeCobra?.takeIf { state.avisoDelCobro == null }
    val puedeReintentar = aviso != null && if (avisoDeLaTarjeta != null) {
        !state.revisandoSaldo
    } else {
        // D86: con algo propio sin subir (o sin cuenta), se puede volver a leer a mano. D19 (Codex r2 #4): también una mesa
        // abierta sin red aquí cuyo saldo no se pudo leer de la cola (antes quedaba en gris sin salida).
        state.pendienteSinSubir != null || (state.check == null && !state.isProvisional) ||
            // hz:d9cc7052:D2 (Codex r3 #2): se la pueden regresar.
            aviso == state.mesaDeOtro ||
            (state.isProvisional && aviso == SALDO_NO_RECUPERADO)
    }
    val razonDeLaTarjeta = when {
        state.cierraEnCero -> null // hz:f0b1dac7:D1: en $0.00 no hay botón de tarjeta.
        !state.cardPaymentEnabled -> state.cardPaymentDisabledReason
        !cardSupportsThisSplit -> "División no disponible en este equipo — cobra el total o usa efectivo"
        else -> null
    }
    // D17 (PAX, 17-nov): con algo propio sin subir (p. ej. una tarjeta en la cola) o un cambio en camino, la razón de la
    // tarjeta es la MISMA frase que el aviso de arriba y salía dos veces seguidas: si ya se dijo, no se repite.
    return AvisosDelPie(
        aviso = aviso,
        puedeReintentar = puedeReintentar,
        razonDeLaTarjeta = razonDeLaTarjeta?.takeIf { it != aviso },
    )
}

@Composable
private fun CheckoutBottomBar(
    chargeableAmount: BigDecimal,
    state: TableCheckoutState,
    onPayCash: () -> Unit,
    onPayCard: () -> Unit,
    onCalcularElCambio: () -> Unit = {},
    onRetryLoad: () -> Unit = {},
    onEntendidoAvisoDelCobro: () -> Unit = {},
    onEntendidoDescuentoSinConexion: () -> Unit = {},
) {
    // 🔴 Contrato verificado, no asumido (Task 8): la pantalla de pago con
    // tarjeta de Nexgo (`AngelPayPaymentScreen`) NO expone `splitType` /
    // `equalPartsPartySize` / `paidProductIds` — solo `initialAmount` +
    // `orderId`. Sin esos parámetros, un cargo dividido ahí no tiene forma
    // de decirle al server CÓMO se dividió. Blumon (PAX, `PaymentScreen`) sí
    // los soporta — mismo contrato que `SplitByProductScreen`/
    // `SplitByPersonScreen` ya prueban en producción. Mientras eso no
    // cambie, TARJETA + división distinta de "cuenta completa" solo se
    // ofrece en PAX.
    val cardSupportsThisSplit = state.splitType == CheckoutSplitType.FULLPAYMENT || BuildConfig.ENABLE_PAX_SDK
    // D9: una sola reserva de cobro — con efectivo esperando respuesta o una tarjeta abriéndose, el otro botón espera.
    // D9 (encargo 49276c): tras entregar una tarjeta, los dos esperan a que se relea la cuenta.
    val cobroEnCurso = state.isProcessingCash || state.isHandingOffToCard || state.saldoPorConfirmar
    val cardAvailable = state.cardPaymentEnabled && cardSupportsThisSplit && chargeableAmount > BigDecimal.ZERO
    val cardEnabled = cardAvailable && !cobroEnCurso
    val cashSupportsThisSplit = state.splitType != CheckoutSplitType.PERPRODUCT
    // D86: sin cuenta leída ni saldo sin red seguro, el efectivo espera con su razón (nunca cobra con un número que no es el de la cuenta).
    val efectivoBloqueadoPor = state.efectivoBloqueadoPor
    val hayEfectivo = efectivoDisponible(state, chargeableAmount)
    val cashEnabled = hayEfectivo && !cobroEnCurso

    Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        // D19: el desenlace de un cobro en efectivo que no entró. En el pie y no en un aviso pasajero: se queda hasta «Entendido»
        // (Codex r4 #3: con tiempo, se agotaba debajo del bloqueo remoto sin verse) y no tapa los demás avisos (Codex r5 #2).
        avisoDelCobroVisible(state)?.let { avisoDelCobro ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = avisoDelCobro,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onEntendidoAvisoDelCobro) { Text("Entendido") }
            }
        }
        // D2 (Codex r6): el descuento de producto o categoría que no se pudo confirmar sin red. Mismo pie hasta «Entendido» que D19, sin rojo:
        // sin red es un estado normal.
        state.descuentoSinConexion?.let { descuentoSinConexion ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = descuentoSinConexion,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onEntendidoDescuentoSinConexion) { Text("Entendido") }
            }
        }
        val pie = avisosDelPie(state, cardSupportsThisSplit)
        val aviso = pie.aviso
        if (aviso != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = aviso,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (pie.puedeReintentar) {
                    TextButton(onClick = onRetryLoad) { Text("Reintentar") }
                }
            }
        }
        val cardReason = pie.razonDeLaTarjeta
        if (cardReason != null) {
            Text(
                text = cardReason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.Space4, vertical = Spacing.Space1),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Space3),
        ) {
            // hz:f0b1dac7:D1: una cuenta regalada completa (Total $0.00) no tenía con qué cerrarse; se cierra con un efectivo de $0.00.
            if (state.cierraEnCero) {
                CheckoutChargeButton(
                    label = TEXTO_CERRAR_EN_CERO,
                    amountText = null,
                    onClick = onPayCash,
                    enabled = !cobroEnCurso && efectivoBloqueadoPor == null && state.cierreEnCeroEsperaPor == null,
                    loading = state.isProcessingCash,
                    icon = Icons.Default.Payments,
                    modifier = Modifier.weight(1f),
                )
            } else {
                CheckoutChargeButton(
                    label = if (!cashSupportsThisSplit) "Efectivo no disponible" else "Efectivo",
                    amountText = montoDelBotonEfectivo(state, chargeableAmount, cashSupportsThisSplit)?.let(::moneyDisplay),
                    onClick = onPayCash,
                    enabled = cashEnabled,
                    loading = state.isProcessingCash,
                    icon = Icons.Default.Payments,
                    modifier = Modifier.weight(1f),
                )
                CheckoutChargeButton(
                    label = if (cardAvailable) "Tarjeta" else "Tarjeta no disponible",
                    amountText = if (cardAvailable) moneyDisplay(chargeableAmount) else null,
                    onClick = onPayCard,
                    enabled = cardEnabled,
                    loading = state.isHandingOffToCard,
                    icon = Icons.Default.CreditCard,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        // hz:d9cc7052:D2 (3b): opcional; el efectivo exacto sigue en un toque (D49).
        if (hayEfectivo) {
            TextButton(onClick = onCalcularElCambio, enabled = cashEnabled, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("¿Le dieron más? Calcular el cambio")
            }
        }
    }
}

/**
 * 🔴 Bug real encontrado EN HARDWARE (PAX A910S, Task 8) — verificado en
 * capturas de esta misma sesión (`t8-pax-16/17/18/29-*.png`, magnificadas):
 * el `AvoqadoButton` genérico (`core/presentation/components/AvoqadoButton.kt`)
 * pone `text` en una sola `Text` sin `maxLines`, dentro de un `Button` con
 * altura FIJA de 48dp (`Size.ButtonHeight`). "Efectivo · $845.50" no cabe en
 * una línea a la mitad del ancho de la barra — Compose lo envuelve a 2
 * líneas, pero el botón sigue recortando a 48dp: la línea 1 ("Efectivo ·")
 * se ve, la línea 2 (el MONTO) queda cortada casi por completo. El mesero
 * no puede leer cuánto está a punto de cobrar — exactamente el riesgo que
 * marcó el founder ("si lo hace mal o feo puede enojar al cliente").
 *
 * Fix LOCAL a esta pantalla (no se tocó `AvoqadoButton.kt` — es un
 * componente compartido por toda la app y no hay evidencia de que otras
 * pantallas disparen este mismo ancho de texto; cambiar su comportamiento
 * global es un riesgo aparte, fuera del alcance de Task 8). Layout propio de
 * 2 líneas con altura suficiente: etiqueta arriba, monto en `titleMedium`
 * bold abajo — SIEMPRE en su propia línea, nunca concatenado con el label
 * en una sola `Text`. `maxLines = 1` + `Ellipsis` en cada línea como red de
 * seguridad ante un monto absurdamente largo, no como mecanismo principal.
 */
@Composable
private fun CheckoutChargeButton(
    label: String,
    amountText: String?,
    onClick: () -> Unit,
    enabled: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.height(64.dp),
        shape = RoundedCornerShape(percent = 50),
        contentPadding = PaddingValues(horizontal = Spacing.Space3, vertical = Spacing.Space2),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = LocalContentColor.current,
                strokeWidth = 2.dp,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(Spacing.Space2))
                Column(horizontalAlignment = Alignment.Start) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (amountText != null) {
                        Text(
                            text = amountText,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Confirmación de recibo tras un cobro en EFECTIVO — cierra la asimetría con
 * TARJETA descrita en el KDoc de [TableCheckoutViewModel]: TARJETA siempre
 * terminaba en la pantalla de éxito de "Cobrar" (con recibo); EFECTIVO se
 * quedaba mudo. Se muestra en TODO cobro (encolado o no) — ver KDoc de
 * [CashReceiptSummary].
 *
 * La invitación a calificar SOLO aparece cuando [CashReceiptSummary.isSettlingPayment]
 * es true — pedirla en cada pago de una cuenta dividida generaría un `Review`
 * por split para la MISMA visita y sesgaría el promedio del venue (regla dura
 * del founder, verificada contra `avoqado-server/prisma/schema.prisma:3716`:
 * `Review.venueId` promedia TODOS los reviews del venue). No hay picker de
 * estrellas aquí a propósito: `applyPayCash` (server) todavía no acepta un
 * campo `rating` en el payload de `PAY_CASH` — construir un selector que
 * capture un número y no lo mande a ningún lado sería peor que no tener uno
 * (el mesero/cliente creería que quedó guardado). En su lugar se apoya en el
 * canal que YA funciona hoy: la página del recibo digital (`receiptUrl`)
 * expone su propio formulario de review (`receiptReview.tpv.service.ts`,
 * ruta pública), así que EXISTE una forma real de calificar — esta pantalla
 * solo decide CUÁNDO invitar a usarla.
 */
/** hz:f0b1dac7:D1: un cierre en $0.00 (cuenta regalada) no es un «cobro». */
internal fun tituloDelRecibo(receipt: CashReceiptSummary): String {
    val cierre = receipt.totalAmount.signum() == 0
    return when {
        cierre -> "Cuenta cerrada"
        receipt.queued -> "Cobro guardado"
        else -> "Cobro registrado"
    }
}

@Composable
private fun CashReceiptDialog(
    receipt: CashReceiptSummary,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Payments, contentDescription = null) },
        title = { Text(tituloDelRecibo(receipt)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.Space1)) {
                if (!receipt.orderNumber.isNullOrBlank()) {
                    Text("Folio: ${receipt.orderNumber}", style = MaterialTheme.typography.bodyMedium)
                }
                Text("Cobrado: ${moneyDisplay(receipt.amount)}", style = MaterialTheme.typography.bodyMedium)
                if (receipt.tipAmount > BigDecimal.ZERO) {
                    Text("Propina: ${moneyDisplay(receipt.tipAmount)}", style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "Total: ${moneyDisplay(receipt.totalAmount)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                lineaDelCambio(receipt)?.let { Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(Spacing.Space2))
                when {
                    receipt.queued -> Text(
                        "Sin conexión — el ticket digital estará disponible en cuanto este cobro se sincronice.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    receipt.receiptUrl != null -> Text(
                        if (receipt.autofacturaAvailable) "El ticket digital incluye acceso a autofactura." else "Ticket digital disponible para compartir.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> Text(
                        "Este cobro no generó ticket digital.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (receipt.isSettlingPayment && receipt.receiptUrl != null) {
                    Spacer(Modifier.height(Spacing.Space2))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = null,
                            tint = MaterialTheme.avoqadoColors.statusSuccess,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(Spacing.Space1))
                        Text(
                            "Cuenta saldada — comparte el ticket para que el cliente pueda calificar la visita.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        },
        dismissButton = if (receipt.receiptUrl != null) {
            {
                TextButton(onClick = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, receipt.receiptUrl)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Compartir ticket"))
                }) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.Space1))
                    Text("Compartir")
                }
            }
        } else {
            null
        },
    )
}

private fun moneyDisplay(amount: BigDecimal): String {
    val scaled = amount.setScale(2, RoundingMode.HALF_UP)
    return if (scaled < BigDecimal.ZERO) "-$${scaled.abs().toPlainString()}" else "$${scaled.toPlainString()}"
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 480, heightDp = 480, name = "NEXGO 480×480 — cuenta completa")
@Composable
private fun TableCheckoutScreenNexgoPreview() {
    AvoqadoTheme {
        TableCheckoutScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "5", orderId = "order-1", total = BigDecimal("845.50")),
            state = TableCheckoutState(
                isLoading = false,
                check = previewCheck(),
                remaining = BigDecimal("845.50"),
            ),
            chargeableAmount = BigDecimal("845.50"),
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onRetryLoad = {},
            onSelectSplitType = {},
            onCustomAmountChanged = {},
            onEqualPartsChanged = {},
            onEqualPartsPayingForChanged = {},
            onToggleItem = {},
            onTipChanged = {},
            onPayCash = {},
            onPayCard = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 720, heightDp = 1280, name = "PAX A920 — sin red + partes iguales")
@Composable
private fun TableCheckoutScreenPaxPreview() {
    AvoqadoTheme {
        TableCheckoutScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "12", orderId = "order-1", total = BigDecimal("845.50")),
            state = TableCheckoutState(
                isLoading = false,
                check = previewCheck(),
                splitType = CheckoutSplitType.EQUALPARTS,
                equalParts = 3,
                equalPartsPayingFor = 1,
                remaining = BigDecimal("845.50"),
                isOnline = false,
            ),
            chargeableAmount = BigDecimal("281.84"),
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onRetryLoad = {},
            onSelectSplitType = {},
            onCustomAmountChanged = {},
            onEqualPartsChanged = {},
            onEqualPartsPayingForChanged = {},
            onToggleItem = {},
            onTipChanged = {},
            onPayCash = {},
            onPayCard = {},
        )
    }
}

/** D15 (Codex r4 #2): la PAX real mide 360 × 640 dp; la rebaja fija junto a una normal, con «Quitar» en gris y su nota. */
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "PAX 360x640 — rebaja fija del cobro de vales (D15)")
@Composable
private fun RebajaFijaPaxPreview() {
    AvoqadoTheme {
        CheckSummaryCard(check = previewCheck(), remaining = BigDecimal("845.50"))
    }
}

/** D2 (Codex r6 y r8): el pie con «Sin conexión: no pudimos confirmar el descuento…» hasta «Entendido», en la PAX real (360 × 640 dp). */
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "PAX 360x640 — descuento sin conexión (D2)")
@Composable
private fun DescuentoSinConexionPaxPreview() {
    AvoqadoTheme {
        CheckoutBottomBar(
            chargeableAmount = BigDecimal("845.50"),
            state = TableCheckoutState(
                isLoading = false,
                check = previewCheck(),
                remaining = BigDecimal("845.50"),
                descuentoSinConexion = "Sin conexión: no pudimos confirmar el descuento. Cuando la cuenta se sincronice, revisa el total: si el descuento falta y todavía corresponde, dalo otra vez.",
            ),
            onPayCash = {},
            onPayCard = {},
        )
    }
}

private fun previewCheck(): OrderDetail = OrderDetail(
    id = "order-1",
    subtotal = BigDecimal("900.00"),
    discountAmount = BigDecimal("100.00"),
    serviceChargeAmount = BigDecimal("45.50"),
    total = BigDecimal("845.50"),
    orderDiscounts = listOf(
        OrderDiscountLine(id = "d1", name = "Cliente frecuente", amount = BigDecimal("100.00")),
        // D15: la rebaja fija del cobro de vales (Quitar en gris + nota).
        OrderDiscountLine(id = "d2", name = "10 % producto", amount = BigDecimal("10.00"), congeladoPorVales = true),
    ),
    serviceCharges = listOf(OrderServiceChargeLine(id = "s1", name = "Propina automática 6 personas", amount = BigDecimal("45.50"))),
    items = listOf(
        OrderDetailItem(id = "i1", productName = "Café americano", quantity = 2, unitPrice = BigDecimal("45.00"), total = BigDecimal("90.00")),
        OrderDetailItem(id = "i2", productName = "Croissant", quantity = 1, unitPrice = BigDecimal("55.00"), total = BigDecimal("55.00")),
    ),
)

/** D15: cómo se enseña el «Quitar» de una rebaja de la cuenta en Mesas. `razon` no nula = tocar la fila la explica. */
internal data class QuitarDeLaRebaja(
    val ensenaQuitar: Boolean,
    val activo: Boolean,
    val nota: String? = null,
    val razon: String? = null,
)

internal const val NOTA_REBAJA_FIJA = "Fija: viene del cobro de vales"
internal const val RAZON_REBAJA_FIJA =
    "Esta rebaja quedó fija al cobrar los vales y no se quita desde la caja. Si hay que cambiarla, avisa a un encargado."

/**
 * D15 (18-nov): la rebaja que quedó fija al cobrar vales (`congeladoPorVales`, del SERVIDOR) enseña su «Quitar» en GRIS con su nota, y
 * tocar la fila dice sólo por qué (sin mandar a una acción que en ese estado podría estar bloqueada: abono, sin red, conciliación).
 * Las demás siguen como hoy: «Quitar» sólo con id real, apagado mientras se quita otra, y el SERVIDOR decide al tocar.
 */
internal fun quitarDeLaRebaja(discount: OrderDiscountLine, quitandoOtra: Boolean): QuitarDeLaRebaja = when {
    discount.id.isBlank() -> QuitarDeLaRebaja(ensenaQuitar = false, activo = false)
    discount.congeladoPorVales ->
        QuitarDeLaRebaja(ensenaQuitar = true, activo = false, nota = NOTA_REBAJA_FIJA, razon = RAZON_REBAJA_FIJA)
    else -> QuitarDeLaRebaja(ensenaQuitar = true, activo = !quitandoOtra)
}
