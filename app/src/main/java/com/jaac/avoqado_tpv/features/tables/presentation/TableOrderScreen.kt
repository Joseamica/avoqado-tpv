package com.jaac.avoqado_tpv.features.tables.presentation

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AssignmentInd
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventSeat
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoFullScreenLoading
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoSecondaryButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.components.DescuentoDelRenglon
import com.jaac.avoqado_tpv.core.presentation.components.LineaDeRebaja
import com.jaac.avoqado_tpv.core.presentation.systemui.ImmersiveSystemUiEffect
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_CAMBIOS
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_COBRO
import com.jaac.avoqado_tpv.features.tables.data.SaldoSinRed
import com.jaac.avoqado_tpv.features.tables.data.SepararCuenta
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeExtras
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeExtrasEnviados
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.nombre
import com.jaac.avoqado_tpv.features.tables.domain.model.personas
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * `TableOrderScreen` (Plan C, Task 7) — lo ya enviado a cocina (por rondas) vs
 * lo pendiente de enviar. Ver KDoc de [TableOrderViewModel] para el alcance
 * exacto y lo que se dejó fuera a propósito.
 *
 * Offline: una ronda enviada sin red se ve IGUAL de enviada que una online —
 * solo con la etiqueta "Por sincronizar", nunca un diálogo de error (regla de
 * oro de `offline-first-y-hub-lan.md` §2.3, y el defecto real que ya mordió a
 * `AngelPayPaymentViewModel` en Pagos).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TableOrderScreen(
    onNavigateBack: () -> Unit,
    onAddProducts: () -> Unit,
    onNavigateToCheckout: () -> Unit,
    modifier: Modifier = Modifier,
    /** «Enviar ronda» se tocó en el menú: se envía desde aquí, por el camino de siempre. */
    enviarRonda: Boolean = false,
    alAtenderEnviarRonda: () -> Unit = {},
    viewModel: TableOrderViewModel = hiltViewModel(),
) {
    val session by viewModel.tableSession.active.collectAsStateWithLifecycle()
    val check by viewModel.check.collectAsStateWithLifecycle()
    val isLoadingCheck by viewModel.isLoadingCheck.collectAsStateWithLifecycle()
    val checkLoadFailed by viewModel.checkLoadFailed.collectAsStateWithLifecycle()
    val isSending by viewModel.isSending.collectAsStateWithLifecycle()
    val porMandar by viewModel.porMandar.collectAsStateWithLifecycle()
    val sendTakingLong by viewModel.sendTakingLong.collectAsStateWithLifecycle()
    val pendingLines by viewModel.pendingLines.collectAsStateWithLifecycle()
    val productosSinEnviar by viewModel.productosSinEnviar.collectAsStateWithLifecycle()
    val queuedLines by viewModel.queuedLines.collectAsStateWithLifecycle()
    val recienEnviadas by viewModel.recienEnviadas.collectAsStateWithLifecycle()
    val porActualizar by viewModel.porActualizar.collectAsStateWithLifecycle()
    val rondaSinSubir by viewModel.rondaSinSubir.collectAsStateWithLifecycle()
    val totalPorCambiar by viewModel.totalPorCambiar.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val avisoDePrecio by viewModel.avisoDePrecio.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val readOnly by viewModel.readOnly.collectAsStateWithLifecycle()
    val esperaSaberDeQuienEs by viewModel.esperaSaberDeQuienEs.collectAsStateWithLifecycle()
    val readOnlyForPayment by viewModel.readOnlyForPayment.collectAsStateWithLifecycle()
    val lockOwnerName by viewModel.lockOwnerName.collectAsStateWithLifecycle()
    val saldoSinRed by viewModel.saldoSinRed.collectAsStateWithLifecycle()
    val efectivoPorConfirmar by viewModel.efectivoPorConfirmar.collectAsStateWithLifecycle()
    val cuentaAparte by viewModel.cuentaAparte.collectAsStateWithLifecycle()
    val abriendoCuentaAparte by viewModel.abriendoCuentaAparte.collectAsStateWithLifecycle()
    // hz:80ad6cb1:D2: al regresar de «Cobrar» (y sólo de ahí), la cuenta se relee: el descuento puesto ahí sale aquí y en «Pagar».
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        viewModel.alVolverAlFrente()
        onPauseOrDispose { viewModel.alDejarElFrente() }
    }
    LaunchedEffect(enviarRonda) {
        if (enviarRonda) {
            alAtenderEnviarRonda()
            viewModel.enviarDesdeElMenu()
        }
    }

    // Fase 1 (2026-08-03) — SPLIT_ORDER · COMP_ORDER · MOVE_ORDER.
    val separable by viewModel.separable.collectAsStateWithLifecycle()
    val hojaDeSeparar by viewModel.separar.collectAsStateWithLifecycle()
    val cuentaNueva by viewModel.cuentaNueva.collectAsStateWithLifecycle()
    val isComping by viewModel.isComping.collectAsStateWithLifecycle()
    val compTerminadas by viewModel.compTerminadas.collectAsStateWithLifecycle()
    val isMoving by viewModel.isMoving.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val servidorContesta by viewModel.servidorContesta.collectAsStateWithLifecycle()
    val availableTargetTables by viewModel.availableTargetTables.collectAsStateWithLifecycle()
    val isLoadingTargetTables by viewModel.isLoadingTargetTables.collectAsStateWithLifecycle()
    val targetTablesUnavailable by viewModel.targetTablesUnavailable.collectAsStateWithLifecycle()

    // Fase 2 (2026-08-03) — MERGE_ORDERS · CANCEL_ORDER · ASSIGN_ORDER.
    val isMerging by viewModel.isMerging.collectAsStateWithLifecycle()
    val mergeCandidates by viewModel.mergeCandidates.collectAsStateWithLifecycle()
    val isLoadingMergeCandidates by viewModel.isLoadingMergeCandidates.collectAsStateWithLifecycle()
    val mergeCandidatesUnavailable by viewModel.mergeCandidatesUnavailable.collectAsStateWithLifecycle()
    val isCancelling by viewModel.isCancelling.collectAsStateWithLifecycle()
    val isAssigning by viewModel.isAssigning.collectAsStateWithLifecycle()
    val activeStaff by viewModel.activeStaff.collectAsStateWithLifecycle()
    val isLoadingActiveStaff by viewModel.isLoadingActiveStaff.collectAsStateWithLifecycle()
    val activeStaffStale by viewModel.activeStaffStale.collectAsStateWithLifecycle()
    val activeStaffUnavailable by viewModel.activeStaffUnavailable.collectAsStateWithLifecycle()

    // Fase 3 (2026-08-03) — SPLIT_BY_SEAT · UPDATE_DETAILS.
    val isSplittingBySeat by viewModel.isSplittingBySeat.collectAsStateWithLifecycle()
    val isUpdatingDetails by viewModel.isUpdatingDetails.collectAsStateWithLifecycle()

    var showCompSheet by remember { mutableStateOf(false) }
    var showMoveSheet by remember { mutableStateOf(false) }
    var showMergeSheet by remember { mutableStateOf(false) }
    var showCancelSheet by remember { mutableStateOf(false) }
    var cancelTriggered by remember { mutableStateOf(false) }
    var preguntaAlSalir by remember { mutableStateOf(false) }
    var showAssignSheet by remember { mutableStateOf(false) }
    var showSplitBySeatDialog by remember { mutableStateOf(false) }
    var showEditDetailsSheet by remember { mutableStateOf(false) }
    var compTriggered by remember { mutableStateOf(false) }
    var moveTriggered by remember { mutableStateOf(false) }
    var mergeTriggered by remember { mutableStateOf(false) }
    var assignTriggered by remember { mutableStateOf(false) }
    var splitBySeatTriggered by remember { mutableStateOf(false) }
    var editDetailsTriggered by remember { mutableStateOf(false) }

    // Cada sheet se auto-cierra cuando SU acción termina (éxito o error — el
    // error ya se muestra en el snackbar compartido) — nunca antes, para que
    // el mesero vea el spinner del botón mientras la acción está en vuelo.
    // También con `error`: si se negó sin esperar, Compose nunca ve el `true` y la hoja se quedaba tapando el aviso.
    // Cortesía: por el contador y no por la bajada de isComping (D4): si termina sin esperar, Compose nunca ve el true.
    LaunchedEffect(compTerminadas) {
        if (compTriggered) {
            showCompSheet = false
            compTriggered = false
        }
    }
    LaunchedEffect(isMoving, error) {
        if (moveTriggered && !isMoving) {
            showMoveSheet = false
            moveTriggered = false
        }
    }
    LaunchedEffect(isMerging, error) {
        if (mergeTriggered && !isMerging) {
            showMergeSheet = false
            mergeTriggered = false
        }
    }
    LaunchedEffect(isAssigning, error) {
        if (assignTriggered && !isAssigning) {
            showAssignSheet = false
            assignTriggered = false
        }
    }
    LaunchedEffect(isSplittingBySeat, error) {
        if (splitBySeatTriggered && !isSplittingBySeat) {
            showSplitBySeatDialog = false
            splitBySeatTriggered = false
        }
    }
    LaunchedEffect(isUpdatingDetails, error) {
        if (editDetailsTriggered && !isUpdatingDetails) {
            showEditDetailsSheet = false
            editDetailsTriggered = false
        }
    }
    // Si se canceló, la sesión se limpia y se sale al plano (ver KDoc de TableOrderViewModel.cancelled); si no se pudo, la hoja
    // se quita para que se lea por qué.
    LaunchedEffect(isCancelling, error) {
        if (cancelTriggered && !isCancelling) {
            showCancelSheet = false
            cancelTriggered = false
        }
    }

    val activeSession = session
    if (activeSession == null) {
        // No debería pasar (se llega aquí SOLO tras abrir/ver una mesa), pero
        // si la sesión se limpió por fuera (p.ej. otra pestaña de navegación)
        // salir al plano es más seguro que una pantalla vacía sin salida.
        val context = LocalContext.current
        LaunchedEffect(Unit) {
            // hz:1fe59a0f:D1: «Cancelar cuenta» limpia la sesión y salta al plano antes de que el Snackbar alcance a salir; el aviso
            // («Sin conexión — cancelación guardada; se sincronizará sola») se dice con un Toast, que sigue en el plano. Mismo
            // recurso que «Cobrar mesa» al saltar al plano (CobroDeMesaEnLaNavegacion).
            if (viewModel.cancelled.value) viewModel.avisoAlSalir?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
            onNavigateBack()
        }
        return
    }

    // 🔴 Bug real encontrado EN HARDWARE (NEXGO N86, Task 7): el botón físico
    // de "Atrás" (o el gesto del sistema) NO pasa por el ícono de flecha del
    // topbar — sin este handler, salía de la pantalla sin llamar
    // `exitToFloor()`, dejando la sesión de mesa activa "colgada": el plano
    // seguía marcando esa mesa como "Tu mesa" aunque el mesero ya estuviera
    // parado en otra. Mismo patrón ya usado en `SerializedSaleScreen.kt`.
    val salirAlPlano: () -> Unit = {
        viewModel.exitToFloor()
        onNavigateBack()
    }
    // hz:403fe421:D6: la flecha y el botón físico salían sin preguntar y lo capturado se borraba. Mismo aviso que el POS.
    val intentarSalir: () -> Unit = { if (viewModel.productosSinEnviar.value > 0) preguntaAlSalir = true else salirAlPlano() }
    AtrasDelAparato(intentarSalir)

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(notice) {
        notice?.let {
            // También si se sale a media frase: al volver de «Cobrar» salía otra vez «Ronda enviada a cocina» (N86, 23-dic).
            try {
                snackbarHostState.avisar(it)
            } finally {
                viewModel.consumeNotice(it)
            }
        }
    }
    // hz:nube0000:na9926fa: espera a que no haya otro aviso («Ronda enviada a cocina», un error). Si uno lo corta, vuelve a salir completo; si ya
    // se estaba viendo y se sale de aquí, no se repite al volver de «Agregar».
    LaunchedEffect(avisoDePrecio, notice == null && error == null) {
        if (notice == null && error == null) avisoDePrecio?.let {
            try {
                snackbarHostState.showSnackbar(it, duration = SnackbarDuration.Long)
            } finally {
                if (viewModel.notice.value == null && viewModel.error.value == null) viewModel.consumeAvisoDePrecio(it)
            }
        }
    }
    // También con el contador de cortesías (D4, Codex r1 y r3): si la 2.ª cortesía negada trae el mismo texto con el
    // 1.er aviso aún en pantalla, `error` no cambia; al terminar la cortesía el aviso se vuelve a mostrar completo, y el
    // aviso viejo no lo vacía (consumeError comprueba texto y contador).
    val cortesias = compTerminadas
    LaunchedEffect(error, cortesias) {
        error?.let {
            try {
                snackbarHostState.avisar(it)
            } finally {
                viewModel.consumeError(it, cortesias)
            }
        }
    }

    val irACobrar = {
        viewModel.alIrACobrar() // hz:80ad6cb1:D2: al regresar, la cuenta se relee
        onNavigateToCheckout()
    }
    LaunchedEffect(cuentaNueva) { if (cuentaNueva) irACobrar() }

    TableOrderScreenContent(
        // hz:f0b1dac7:D1 (Codex r3 #3): con el Wi‑Fi conectado sin salida, la cuenta en $0.00 también espera.
        isOnline = isOnline && servidorContesta,
        zonaDelNegocio = viewModel.zonaDelNegocio,
        modifier = modifier,
        session = activeSession,
        check = check,
        isLoadingCheck = isLoadingCheck,
        checkLoadFailed = checkLoadFailed,
        isSending = isSending || porMandar,
        sendTakingLong = sendTakingLong,
        pendingLines = pendingLines,
        queuedLines = queuedLines,
        recienEnviadas = recienEnviadas,
        porActualizar = porActualizar,
        readOnly = readOnly,
        esperaSaberDeQuienEs = esperaSaberDeQuienEs,
        readOnlyForPayment = readOnlyForPayment,
        lockOwnerName = lockOwnerName,
        saldoSinRed = saldoSinRed,
        efectivoPorConfirmar = efectivoPorConfirmar,
        rondaSinSubir = rondaSinSubir,
        totalPorCambiar = totalPorCambiar,
        cuentaAparte = cuentaAparte,
        abriendoCuentaAparte = abriendoCuentaAparte,
        onAbrirCuentaAparte = viewModel::abrirCuentaAparte,
        snackbarHostState = snackbarHostState,
        onNavigateBack = intentarSalir,
        onAddProducts = onAddProducts,
        onSendRound = viewModel::sendRound,
        onCantidad = viewModel::cambiarCantidad,
        onQuitarAutomatico = viewModel::quitarAutomatico,
        onRetryLoad = viewModel::loadCheck,
        onActualizar = viewModel::actualizarCuenta,
        onNavigateToCheckout = irACobrar,
        separable = separable,
        onSplitClick = viewModel::abrirSeparar,
        onCompClick = { showCompSheet = true },
        onMoveClick = {
            showMoveSheet = true
            viewModel.loadAvailableTargetTables()
        },
        onMergeClick = {
            showMergeSheet = true
            viewModel.loadMergeCandidates()
        },
        onCancelClick = { showCancelSheet = true },
        onAssignClick = {
            showAssignSheet = true
            viewModel.loadActiveStaff()
        },
        onSplitBySeatClick = { showSplitBySeatDialog = true },
        onEditDetailsClick = { showEditDetailsSheet = true },
    )

    hojaDeSeparar?.let { hoja ->
        SplitOrderSheet(
            hoja = hoja,
            productos = check?.items.orEmpty(),
            onDismiss = viewModel::cerrarSeparar,
            onConfirm = viewModel::separar,
        )
    }

    if (showCompSheet) {
        CompOrderSheet(
            check = check,
            isComping = isComping,
            isOnline = isOnline,
            onDismiss = { if (!isComping) showCompSheet = false },
            onConfirmWhole = { reason ->
                compTriggered = true
                viewModel.compWholeOrder(reason)
            },
            onConfirmItems = { itemIds, reason ->
                compTriggered = true
                viewModel.compItems(itemIds, reason)
            },
            porLlegar = queuedLines + recienEnviadas,
        )
    }

    if (showMoveSheet) {
        MoveTableSheet(
            tables = availableTargetTables,
            isLoading = isLoadingTargetTables,
            isMoving = isMoving,
            unavailable = targetTablesUnavailable,
            onDismiss = { if (!isMoving) showMoveSheet = false },
            onSelect = { target ->
                moveTriggered = true
                viewModel.moveOrder(target)
            },
            onRetry = viewModel::loadAvailableTargetTables,
        )
    }

    if (showMergeSheet) {
        MergeOrdersSheet(
            cuentas = mergeCandidates,
            isLoading = isLoadingMergeCandidates,
            isMerging = isMerging,
            unavailable = mergeCandidatesUnavailable,
            onDismiss = { if (!isMerging) showMergeSheet = false },
            onSelect = { origen ->
                mergeTriggered = true
                viewModel.mergeOrders(origen)
            },
            onRetry = viewModel::loadMergeCandidates,
        )
    }

    if (showCancelSheet) {
        CancelOrderSheet(
            isCancelling = isCancelling,
            onDismiss = { if (!isCancelling) showCancelSheet = false },
            onConfirm = { reason ->
                cancelTriggered = true
                viewModel.cancelOrder(reason)
            },
        )
    }

    if (preguntaAlSalir) {
        // Si la ronda terminó de mandarse con la pregunta abierta, ya no hay nada que perder: la pregunta se quita sola.
        LaunchedEffect(productosSinEnviar) { if (productosSinEnviar == 0) preguntaAlSalir = false }
        ProductosSinEnviarDialog(
            cantidad = productosSinEnviar,
            seQuedan = viewModel.esDeOtroMesero(),
            onVolver = { preguntaAlSalir = false },
            onDescartar = {
                preguntaAlSalir = false
                salirAlPlano()
            },
        )
    }

    if (showAssignSheet) {
        AssignWaiterSheet(
            staff = activeStaff,
            atiendeId = check?.servedBy?.id,
            isLoading = isLoadingActiveStaff,
            isAssigning = isAssigning,
            unavailable = activeStaffUnavailable,
            stale = activeStaffStale,
            onDismiss = { if (!isAssigning) showAssignSheet = false },
            onSelect = { member ->
                assignTriggered = true
                viewModel.assignOrder(member)
            },
            onRetry = viewModel::loadActiveStaff,
        )
    }

    if (showSplitBySeatDialog) {
        SplitBySeatDialog(
            isSplitting = isSplittingBySeat,
            onDismiss = { if (!isSplittingBySeat) showSplitBySeatDialog = false },
            onConfirm = {
                splitBySeatTriggered = true
                viewModel.splitOrderBySeat()
            },
        )
    }

    if (showEditDetailsSheet) {
        EditDetailsSheet(
            initialName = nombreDeLaCuenta(check, session),
            initialCovers = check?.covers ?: session?.personas,
            isSaving = isUpdatingDetails,
            onDismiss = { if (!isUpdatingDetails) showEditDetailsSheet = false },
            onConfirm = { name, covers ->
                editDetailsTriggered = true
                viewModel.updateOrderDetails(name, covers)
            },
        )
    }
}

/**
 * Lo que dice la pregunta de salir con productos capturados y sin mandar. Mismas palabras que el POS de ANDROID. [seQuedan]: no se sabe
 * todavía si son de otro mesero, y ahí [TableOrderViewModel.exitToFloor] no los borra (auditoría r2 #3).
 */
internal fun textoDeProductosSinEnviar(cantidad: Int, seQuedan: Boolean = false): String {
    val pasa = when {
        seQuedan -> if (cantidad == 1) "se queda guardado en esta mesa" else "se quedan guardados en esta mesa"
        else -> if (cantidad == 1) "se descarta" else "se descartan"
    }
    return "Tienes ${if (cantidad == 1) "1 producto" else "$cantidad productos"} sin enviar a cocina. Si sales ahora $pasa."
}

@Composable
private fun ProductosSinEnviarDialog(cantidad: Int, seQuedan: Boolean = false, onVolver: () -> Unit, onDescartar: () -> Unit) {
    AlertDialog(
        onDismissRequest = onVolver,
        modifier = Modifier.sinDobleToque(),
        // Se tira una comanda: sólo se sale con el botón, nunca por un toque afuera.
        properties = DialogProperties(dismissOnClickOutside = false),
        title = {
            ImmersiveSystemUiEffect()
            Text("Productos sin enviar")
        },
        text = { Text(textoDeProductosSinEnviar(cantidad, seQuedan)) },
        confirmButton = { TextButton(onClick = onVolver) { Text("Volver a la cuenta") } },
        dismissButton = {
            TextButton(
                onClick = onDescartar,
                colors = if (seQuedan) ButtonDefaults.textButtonColors() else ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(if (seQuedan) "Salir" else "Descartar y salir") }
        },
    )
}

@Preview(showBackground = true, widthDp = 360, heightDp = 480, name = "Salir con productos sin enviar (hz:403fe421:D6)")
@Composable
private fun ProductosSinEnviarDialogPreview() {
    AvoqadoTheme { ProductosSinEnviarDialog(cantidad = 3, onVolver = {}, onDescartar = {}) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TableOrderScreenContent(
    modifier: Modifier = Modifier,
    session: TableSession.Active,
    zonaDelNegocio: java.time.ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO,
    check: OrderDetail?,
    isLoadingCheck: Boolean,
    checkLoadFailed: Boolean,
    isSending: Boolean,
    sendTakingLong: Boolean,
    pendingLines: List<PendingRoundCart.Line>,
    queuedLines: List<PendingRoundCart.Line>,
    /** Ver [PendingRoundCart.recienEnviadas]. */
    recienEnviadas: List<PendingRoundCart.Line> = emptyList(),
    /** Ver [TableOrderViewModel.porActualizar]. */
    porActualizar: Boolean = false,
    readOnly: Boolean,
    /**
     * 🔴 NO es `readOnly`. Rige SÓLO el botón "Pagar" — ver KDoc de
     * [TableOrderViewModel.readOnlyForPayment]: el cajero cobra el cheque del
     * mesero (`tables:pay-any`) sin ganar el derecho a editarlo.
     */
    readOnlyForPayment: Boolean,
    lockOwnerName: String?,
    /** D86: ver [TableOrderViewModel.saldoSinRed]. */
    saldoSinRed: SaldoSinRed? = null,
    /** hz:14c40593:D5: ver [TableOrderViewModel.separable]. */
    separable: SepararCuenta.Revisada? = null,
    /** Ver [TableOrderViewModel.rondaSinSubir]. */
    rondaSinSubir: Boolean = false,
    /** Ver [TableOrderViewModel.totalPorCambiar]. */
    totalPorCambiar: Boolean = false,
    /** hz:80ad6cb1:D2 (paso B): ver [TableOrderViewModel.efectivoPorConfirmar]. */
    efectivoPorConfirmar: BigDecimal = BigDecimal.ZERO,
    /** D16: la ronda de esta terminal que cayó en una cuenta aparte de la mesa (`null` si no hay). */
    cuentaAparte: AvisoDeCuentaAparte? = null,
    abriendoCuentaAparte: Boolean = false,
    onAbrirCuentaAparte: () -> Unit = {},
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    esperaSaberDeQuienEs: Boolean = false,
    onAddProducts: () -> Unit,
    onSendRound: () -> Unit,
    /** «−», «+» y «Quitar» de lo que falta por enviar: el renglón y cuántos quedan (0 = se quita). */
    onCantidad: (String, Int) -> Unit = { _, _ -> },
    /** «Quitar» (true) y «Volver a poner» del descuento automático de ese renglón. */
    onQuitarAutomatico: (String, Boolean) -> Unit = { _, _ -> },
    onRetryLoad: () -> Unit,
    onNavigateToCheckout: () -> Unit,
    /** D86 (Codex r6 #3): vuelve a leer la cuenta cuando hay rondas «Por sincronizar» de una mesa del SERVIDOR. */
    onActualizar: () -> Unit = {},
    onSplitClick: () -> Unit = {},
    onCompClick: () -> Unit = {},
    onMoveClick: () -> Unit = {},
    onMergeClick: () -> Unit = {},
    onCancelClick: () -> Unit = {},
    onAssignClick: () -> Unit = {},
    onSplitBySeatClick: () -> Unit = {},
    onEditDetailsClick: () -> Unit = {},
    /** hz:f0b1dac7:D1 (Codex r2 #3): la cuenta regalada completa sólo se cierra con red; sin ella, el aviso de ANDROID. */
    isOnline: Boolean = true,
) {
    val rounds = check?.roundsSentToKitchen() ?: emptyList()
    val pendingCount = pendingLines.sumOf { it.quantity }
    val pendingTotal = pendingLines.fold(BigDecimal.ZERO) { acc, line -> acc + line.lineTotal }
    val checkTotal = check?.total
    // D86: una mesa abierta sin red en ESTA terminal se cobra con su saldo sin red (rondas propias menos efectivo propio).
    val saldoProvisional = (saldoSinRed as? SaldoSinRed.Conocido)?.porPagar
    // hz:14c40593:D5: lo que debe lo dice la cola: se abrió sin red aquí, o es parte de una separación que no ha subido. De ésa sí se sabe qué trae.
    val sinSubir = session.isProvisional || saldoSinRed != null
    val separada = saldoSinRed?.separada == true
    val deLaCola = separable?.cuenta?.renglones.orEmpty().takeIf { check == null && sinSubir }.orEmpty()
    val regaladaCompleta = !sinSubir && check?.regaladaCompleta() == true
    // hz:403fe421:D5: la app se reinició con rondas en la cola: aquí ya no se pueden listar (la cola no trae nombres), pero se dice.
    val mandadoSinVer = queuedLines.isEmpty() && !isSending && rondaSinSubir
    val porSincronizar = queuedLines.isNotEmpty() || mandadoSinVer || totalPorCambiar
    // hz:2eb4740a:D14: lo que falta por enviar, y lo enviado que el total o el saldo todavía no cuentan, puede sacar a la cuenta de $0.00.
    val nadaPorSumar = pendingLines.isEmpty() && (queuedLines + recienEnviadas).all { it.lineTotal.signum() == 0 }
    val motivoSinPagar = if (sinSubir && (porSincronizar || deLaCola.isNotEmpty())) {
        // Lo enviado suma $0.00, por sus descuentos o su precio.
        val enCero = (saldoSinRed as? SaldoSinRed.Conocido)?.rondas?.signum() == 0 && nadaPorSumar
        (saldoSinRed as? SaldoSinRed.EnGris)?.motivo ?: CUENTA_EN_CERO_SIN_RED.takeIf { enCero }
    } else {
        CUENTA_EN_CERO_SIN_RED.takeIf { regaladaCompleta && !isOnline && nadaPorSumar }
    }
    val cerradaPor = check?.takeUnless { sinSubir }?.porQueSeCerro()
    // "Pagar" solo tiene sentido con algo YA en la cuenta (rondas enviadas,
    // no lo pendiente de enviar) — una mesa recién abierta sin nada mandado
    // a cocina no tiene cheque contra el cual cobrar. 🔴 Y cuelga de
    // [readOnlyForPayment], NUNCA de `readOnly` — ver [checkoutButtonVisible].
    val canCheckout = checkoutButtonVisible(
        readOnlyForPayment = readOnlyForPayment,
        isProvisional = sinSubir,
        checkTotal = checkTotal,
        saldoProvisional = saldoProvisional,
        regaladaCompleta = regaladaCompleta && isOnline,
        cerrada = !sinSubir && check?.let { it.anulada() || it.cobrada() } == true,
    )
    // Mover, cancelar, cambiar de mesero y el nombre también valen en una mesa abierta sin red aquí: viajan por la cola con su id local.
    val motivos = motivosDelMenu(
        check = check,
        ajenaDe = if (readOnly) lockOwnerName ?: OTRO_MESERO else null,
        isProvisional = sinSubir,
        separable = separable,
        enviando = isSending,
        actualizando = recienEnviadas.isNotEmpty(),
    )
    val puedeEditar = !readOnly && !esperaSaberDeQuienEs && cerradaPor == null
    // La cuenta ya trae la ronda y su envío todavía no contesta: «Cobrar» espera a que termine.
    val esperaElEnvio = isSending && pendingLines.isEmpty()

    Scaffold(
        // Al quitar un producto, el de abajo sube a su lugar; el «Quitar» de su descuento se vuelve «Volver a poner»; «Enviar ronda» se vuelve
        // «Cobrar», y se prende al saberse de quién es la mesa.
        modifier = modifier.sinDobleToque(pendingLines.map { it.lineId to it.automaticoQuitado } to puedeEditar),
        topBar = {
            Column {
                AvoqadoTopBar(
                    title = session.titulo(nombreDeLaCuenta(check, session)),
                    subtitle = if (separada) "Por sincronizar" else subtituloDeLaCuenta(check, sinSubir),
                    onNavigationClick = onNavigateBack,
                    actions = {
                        if (cerradaPor == null) TableOrderOverflowMenu(
                            motivos = motivos,
                            // Una cuenta armada en la terminal no trae asientos: la opción nunca serviría (ver [splitBySeatEnabled]).
                            conAsientos = splitBySeatEnabled(readOnly = readOnly, hasSentItems = !check?.items.isNullOrEmpty(), check = check),
                            onEditDetailsClick = onEditDetailsClick,
                            onSplitClick = onSplitClick,
                            onSplitBySeatClick = onSplitBySeatClick,
                            onCompClick = onCompClick,
                            onMoveClick = onMoveClick,
                            onMergeClick = onMergeClick,
                            onCancelClick = onCancelClick,
                            onAssignClick = onAssignClick,
                        )
                    },
                )
                if (cerradaPor != null) {
                    OwnershipLockBanner(cerradaPor)
                } else if (readOnly) {
                    OwnershipLockBanner(textoDeMesaAjena(lockOwnerName, sePuedeCobrar = canCheckout))
                }
                cuentaAparte?.let { CuentaAparteBanner(texto = it.texto, abriendo = abriendoCuentaAparte, onAbrir = onAbrirCuentaAparte) }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (cerradaPor != null) PieDeCuentaCerrada(onNavigateBack) else TableOrderBottomBar(
                pendingCount = pendingCount,
                pendingTotal = pendingTotal,
                isSending = isSending,
                sendTakingLong = sendTakingLong,
                puedeEditar = puedeEditar,
                cargando = esperaElEnvio ||
                    isLoadingCheck && isOnline && (check == null || recienEnviadas.isNotEmpty() || porActualizar) && !sinSubir,
                canCheckout = canCheckout && !esperaElEnvio,
                checkTotal = montoDePagar(
                    isProvisional = sinSubir,
                    check = check,
                    saldoProvisional = saldoProvisional,
                    porConfirmar = efectivoPorConfirmar,
                ),
                faltaPorSubir = (porSincronizar || recienEnviadas.isNotEmpty() || porActualizar) && !sinSubir,
                motivoSinPagar = motivoSinPagar,
                onAddProducts = onAddProducts,
                onSendRound = onSendRound,
                onNavigateToCheckout = onNavigateToCheckout,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        // Ver KDoc de [resolveTableOrderBodyState] para el bug real (Mesa
        // M1) que esta distinción cierra: un LOAD_FAILED nunca debe caer en
        // la misma rama que una cuenta genuinamente vacía.
        when (
            resolveTableOrderBodyState(
                isLoadingCheck = isLoadingCheck,
                check = check,
                checkLoadFailed = checkLoadFailed,
                isProvisional = sinSubir,
                hasPendingOrQueuedLines = pendingLines.isNotEmpty() || queuedLines.isNotEmpty() || recienEnviadas.isNotEmpty(),
                sinConexion = !isOnline,
            )
        ) {
            TableOrderBodyState.LOADING -> {
                AvoqadoFullScreenLoading(message = "Cargando cuenta…", modifier = Modifier.padding(padding))
            }

            TableOrderBodyState.LOAD_FAILED -> {
                Box(Modifier.padding(padding).fillMaxSize().padding(horizontal = Spacing.Space4), contentAlignment = Alignment.Center) {
                    AvisoConReintento(
                        texto = cuentaSinCargar(sinConexion = !isOnline, puedeEditar = puedeEditar),
                        boton = "Reintentar",
                        onClick = onRetryLoad,
                        conNube = true,
                        cargando = isLoadingCheck,
                    )
                }
            }

            TableOrderBodyState.CONTENT -> {
                LazyColumn(
                    modifier = Modifier
                        .padding(padding)
                        .fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = Spacing.Space4, vertical = Spacing.Space3),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Space3),
                ) {
                    if (pendingLines.isNotEmpty()) {
                        item(key = "pending-header") { SectionHeader("Por enviar") }
                        items(pendingLines, key = { "pending-${it.lineId}" }) { line ->
                            PendingLineRow(
                                line = line,
                                seEdita = puedeEditar && !isSending,
                                onCantidad = { onCantidad(line.lineId, it) },
                                onQuitarAutomatico = { onQuitarAutomatico(line.lineId, it) },
                            )
                        }
                    }

                    // Sin la cuenta leída, «Reintentar» va en su renglón de abajo.
                    yaMandadas("Enviada a cocina", recienEnviadas, onActualizar.takeUnless { isLoadingCheck || check == null })
                    yaMandadas("Por sincronizar", queuedLines, onActualizar.takeUnless { check == null })

                    if (deLaCola.isNotEmpty()) {
                        item(key = "de-la-cola") { SectionHeader("En la cuenta") }
                        items(deLaCola, key = { "cola-${it.id}" }) {
                            LineRowCard(it.nombre, it.cantidad, it.parteCents?.let { parte -> BigDecimal.valueOf(parte, 2) }, it.extras, null)
                        }
                    }

                    if (check == null && !sinSubir && (isLoadingCheck || checkLoadFailed)) {
                        item(key = "falta-cargar") { FaltaCargarLaCuenta(cargando = isLoadingCheck, onReintentar = onActualizar) }
                    }

                    if (mandadoSinVer && (rounds.isNotEmpty() || pendingLines.isNotEmpty())) {
                        item(key = "mandado-sin-ver") {
                            Text(MANDADO_SIN_VER, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                    if (rounds.isNotEmpty()) {
                        rounds.forEachIndexed { index, round ->
                            item(key = "round-header-${round.sentAt}-$index") {
                                SectionHeader(roundLabel(round.sentAt, rounds.size - index, zonaDelNegocio))
                            }
                            items(round.items, key = { "sent-${it.id}" }) { orderItem ->
                                SentItemRow(orderItem, check?.orderDiscounts.orEmpty().filter { it.itemId == orderItem.id })
                            }
                        }
                    }

                    // hz:80ad6cb1:D2: antes «Ver cuenta» sólo pintaba rondas y el «Pagar · $71.50» no cuadraba con los
                    // productos ($85.00) sin decir por qué. Ahora el mismo desglose de «Cobrar», sin «Quitar».
                    resumenDeVerCuenta(check, sinSubir)?.let { cuenta ->
                        item(key = "resumen") {
                            CheckSummaryCard(
                                check = cuenta,
                                remaining = montoDePagar(isProvisional = false, check = cuenta, saldoProvisional = null, porConfirmar = efectivoPorConfirmar)
                                    ?: cuenta.total,
                                conQuitar = false,
                                porConfirmar = efectivoPorConfirmar,
                            )
                        }
                        if (porSincronizar || recienEnviadas.isNotEmpty()) {
                            item(key = "total-sin-lo-que-falta") {
                                Text(
                                    text = if (porSincronizar) TOTAL_SIN_LO_DE_LA_COLA else "El total todavía no incluye la última ronda.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    if (cerradaPor == null && rounds.isEmpty() && deLaCola.isEmpty() && pendingLines.isEmpty() && queuedLines.isEmpty() && recienEnviadas.isEmpty()) {
                        item(key = "empty") {
                            EmptyOrderState(mandadoSinVer)
                        }
                    }
                }
            }
        }
    }
}

/** Lo que ya salió de aquí y la cuenta todavía no trae. La pantalla se relee sola (D86); si se agotan los intentos, «Actualizar». */
private fun LazyListScope.yaMandadas(titulo: String, lineas: List<PendingRoundCart.Line>, onActualizar: (() -> Unit)?) {
    if (lineas.isEmpty()) return
    item(key = titulo) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.weight(1f)) { SectionHeader(titulo) }
            onActualizar?.let { androidx.compose.material3.TextButton(onClick = it) { Text("Actualizar") } }
        }
    }
    items(lineas, key = { "mandada-${it.lineId}" }) { PendingLineRow(line = it, seEdita = false, onCantidad = {}) }
}

/** Lo que se ve es sólo lo de esta terminal: la cuenta no ha llegado. Al releerse sola cambia la rueda, no el alto del renglón. */
@Composable
private fun FaltaCargarLaCuenta(cargando: Boolean, onReintentar: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(
            text = "Falta cargar el resto de la cuenta.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (cargando) {
            CircularProgressIndicator(modifier = Modifier.padding(end = Spacing.Space3).size(20.dp), strokeWidth = 2.dp)
        } else {
            TextButton(onClick = onReintentar) { Text("Reintentar") }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal const val TOTAL_SIN_LO_DE_LA_COLA = "El total no incluye lo que está por sincronizar."

private const val MANDADO_SIN_VER = "Lo que enviaste sin conexión está guardado en la terminal. Lo verás aquí en cuanto suba."

@Composable
private fun EmptyOrderState(mandadoSinVer: Boolean) {
    Text(
        text = if (mandadoSinVer) MANDADO_SIN_VER else "Todavía no hay nada en esta cuenta.",
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.Space6),
    )
}

/**
 * La cuenta no ha llegado y no hay nada de esta terminal que enseñar. Nunca igual que [EmptyOrderState]: puede haber dinero real esperando (Mesa
 * M1, $199.00 que esta pantalla dejaba de mostrar; ver [resolveTableOrderBodyState]).
 */
internal fun cuentaSinCargar(sinConexion: Boolean, puedeEditar: Boolean): String = when {
    !sinConexion -> "No se pudo cargar la cuenta — puede que ya tenga productos."
    puedeEditar -> "Sin conexión: esta cuenta se ve cuando vuelva. Lo que agregues se guarda y sube solo."
    else -> "Sin conexión: esta cuenta se ve cuando vuelva la conexión."
}

/**
 * Lo que falta por enviar. Mientras no se manda a cocina, la cantidad se corrige y el producto o su descuento automático se quitan aquí
 * mismo; lo que ya va en camino o en la cola (![seEdita]) sólo se lee.
 */
@Composable
internal fun PendingLineRow(
    line: PendingRoundCart.Line,
    seEdita: Boolean,
    onCantidad: (Int) -> Unit,
    onQuitarAutomatico: (Boolean) -> Unit = {},
) {
    val automatico = line.automatico?.takeIf { line.rebajaDelAutomatico > 0 }
    LineRowCard(
        name = line.name,
        // Con «− n +» debajo, la cantidad ya no se repite en el nombre.
        quantity = line.quantity.takeIf { !seEdita },
        // Completo: su descuento se lee en el renglón de abajo.
        total = line.importeCompleto,
        modifiersLabel = etiquetaDeExtras(line.modifiers.map { it.id to it.name }),
        trailingBadge = null,
        descuento = automatico?.let {
            { DescuentoDelRenglon(it, line.rebajaDelAutomatico, line.automaticoQuitado, line.name, onQuitarAutomatico.takeIf { seEdita }) }
        },
        controles = if (!seEdita) null else {
            { CantidadPorEnviar(line.name, line.quantity, onCantidad, quitar = if (automatico == null) "Quitar" else "Quitar producto") }
        },
    )
}

@Composable
private fun CantidadPorEnviar(
    nombre: String,
    cantidad: Int,
    onCantidad: (Int) -> Unit,
    /** «Quitar producto» cuando arriba hay otro «Quitar», el de su descuento. */
    quitar: String,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = Spacing.Space1), verticalAlignment = Alignment.CenterVertically) {
        MasMenos(cantidad, onCantidad, menos = "Uno menos de $nombre", mas = "Uno más de $nombre", puedeMenos = cantidad > 1)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { onCantidad(0) }, modifier = Modifier.semantics { contentDescription = "Quitar $nombre" }) { Text(quitar) }
    }
}

@Composable
private fun SentItemRow(item: OrderDetailItem, descuentos: List<OrderDiscountLine>) {
    LineRowCard(
        name = item.nombre,
        quantity = item.quantity,
        // Como en «Cobrar»: lo regalado va en $0.00.
        total = if (item.isCortesia) BigDecimal.ZERO else item.total,
        modifiersLabel = listOfNotNull(etiquetaDeExtrasEnviados(item.modifiers), item.notes?.trim()?.ifBlank { null }?.let { "Nota: $it" })
            .joinToString("\n").ifBlank { null },
        trailingBadge = if (item.isCortesia) "Cortesía" to MaterialTheme.avoqadoColors.statusInfo else null,
        // Sólo se lee: se quita en el resumen de «Cobrar».
        descuento = if (descuentos.isEmpty()) null else {
            { Column { descuentos.forEach { LineaDeRebaja(it.name.ifBlank { "Descuento" }, it.amount.movePointRight(2).toLong()) } } }
        },
    )
}

@Composable
private fun LineRowCard(
    name: String,
    /** `null` cuando [controles] ya la enseña. */
    quantity: Int?,
    /** `null` = todavía no se sabe. */
    total: BigDecimal?,
    modifiersLabel: String?,
    trailingBadge: Pair<String, Color>?,
    descuento: (@Composable () -> Unit)? = null,
    controles: (@Composable () -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(horizontal = Spacing.Space4, vertical = if (controles == null) Spacing.Space3 else Spacing.Space2)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.Space3)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (quantity == null) name else "${quantity}× $name",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Completos: aquí es donde el mesero revisa lo que pidió antes de mandarlo.
                    modifiersLabel?.let {
                        Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // En su propio renglón: junto a un nombre largo, la etiqueta se partía a media palabra («Por sincroni-zar», N86).
                    trailingBadge?.let { (label, color) ->
                        Spacer(Modifier.padding(top = 2.dp))
                        Box(modifier = Modifier.background(color.copy(alpha = 0.16f), RoundedCornerShape(50))) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = color,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = Spacing.Space2, vertical = 2.dp),
                            )
                        }
                    }
                }
                total?.let { Text(text = pesos(it), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold) }
            }
            descuento?.invoke()
            controles?.invoke()
        }
    }
}

private const val OTRO_MESERO = "otro mesero"

/** Lo que dice la cuenta de otro mesero: qué sí se puede hacer aquí. */
internal fun textoDeMesaAjena(dueno: String?, sePuedeCobrar: Boolean): String =
    "Cuenta de ${dueno ?: OTRO_MESERO}. " + if (sePuedeCobrar) "Puedes cobrarla, no cambiarla." else "Sólo puedes verla."

/** hz:d5513640:D2: sin cargar o sin subir, el que dijo el plano o se escribió al abrirla. En blanco, «Nombre y personas» lo borraba al guardar. */
internal fun nombreDeLaCuenta(check: OrderDetail?, session: TableSession.Active?): String? =
    if (check == null) session?.nombre else check.customerName

/** Debajo de la mesa y el nombre de la cuenta: cuántos son y quién la atiende (lo que haya). */
internal fun subtituloDeLaCuenta(check: OrderDetail?, isProvisional: Boolean): String? = when {
    isProvisional -> "Abierta sin internet"
    else -> listOfNotNull(
        check?.covers?.takeIf { it > 0 }?.let(::personas),
        check?.servedBy?.let { nombreCorto("${it.firstName} ${it.lastName}") }?.ifBlank { null }?.let { "Atiende $it" },
    ).joinToString(" · ").ifBlank { null }
}

@Composable
private fun OwnershipLockBanner(texto: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.avoqadoColors.statusWarning.copy(alpha = 0.18f))
            .padding(horizontal = Spacing.Space4, vertical = Spacing.Space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.avoqadoColors.statusWarning,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.padding(start = Spacing.Space2))
        Text(
            text = texto,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * D16: «Tu ronda no se perdió…» con el botón para abrir la cuenta aparte. Informativo (azul), no de error. Mientras lee la
 * cuenta aparte, el botón dice «Abriendo…» y no se puede volver a tocar.
 */
@Composable
private fun CuentaAparteBanner(texto: String, abriendo: Boolean, onAbrir: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.avoqadoColors.statusInfo.copy(alpha = 0.15f))
            .padding(horizontal = Spacing.Space4, vertical = Spacing.Space2),
    ) {
        Text(
            text = texto,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        TextButton(onClick = onAbrir, enabled = !abriendo, modifier = Modifier.align(Alignment.End)) {
            Text(if (abriendo) "Abriendo…" else "Abrir cuenta aparte")
        }
    }
}

/** Por qué cada acción de ⋮ está apagada (`null` = se puede). Sale debajo de su nombre. */
internal data class MotivosDelMenu(
    /** Nombre y personas, mover a otra mesa y cambiar de mesero. */
    val cambiar: String?,
    val separar: String?,
    val cortesia: String?,
    val juntar: String?,
    val cancelar: String?,
)

internal fun motivosDelMenu(
    check: OrderDetail?,
    ajenaDe: String?,
    isProvisional: Boolean,
    enviando: Boolean,
    /** La ronda ya entró y la cuenta que se ve todavía no la trae. */
    actualizando: Boolean = false,
    separable: SepararCuenta.Revisada? = null,
): MotivosDelMenu {
    val ajena = ajenaDe?.let { "Cuenta de $it" }
    val ronda = if (enviando) "La ronda se está enviando" else "La cuenta se está actualizando".takeIf { actualizando }
    val enviados = check?.items.orEmpty()
    // Separar y regalar van contra productos que el SERVIDOR ya conoce.
    val sinEnviados = when {
        enviados.isNotEmpty() -> null
        isProvisional -> SIN_SINCRONIZAR
        check == null -> SIN_CARGAR
        else -> "Primero envía la ronda a cocina"
    }
    // El SERVIDOR rechaza separar, cortesía, juntar y cancelar con un abono: el dinero ya quedó amarrado a esta cuenta.
    val conPago = "Ya tiene un pago".takeIf { (check?.tarjeta?.pagado ?: check?.paidAmount ?: BigDecimal.ZERO).signum() > 0 }
    // hz:14c40593:D5: también el que esta terminal cobró y el SERVIDOR todavía no conoce.
    val conCobro = conPago ?: "Ya tiene un pago".takeIf { separable?.motivo == SEPARAR_CON_COBRO }
    return MotivosDelMenu(
        cambiar = ajena,
        separar = ajena ?: conPago ?: when {
            separable == null -> SEPARAR_CON_CAMBIOS.takeIf { isProvisional } ?: sinEnviados ?: SIN_CARGAR
            // Uno se va y otro se queda: con uno solo la hoja se abría y nunca dejaba confirmar.
            !separable.tieneQueSeparar -> "Necesita dos productos o más"
            else -> separable.motivo
        },
        cortesia = ajena ?: sinEnviados ?: conCobro ?: "Ya todo es cortesía".takeIf { enviados.all { it.isCortesia } },
        // Juntar no resuelve una cuenta con id local.
        juntar = ajena ?: SIN_SINCRONIZAR.takeIf { isProvisional } ?: conCobro ?: ronda,
        cancelar = ajena ?: conPago ?: ronda,
    )
}

/** La cuenta todavía tiene la llave de la terminal. También pasa con internet (la de barra se abre por la cola): «Necesita internet» no era cierto. */
private const val SIN_SINCRONIZAR = "Espera a que la mesa se sincronice"
private const val SIN_CARGAR = "La cuenta todavía no carga"

/**
 * Las demás acciones de la cuenta, en un solo ⋮. «Cancelar cuenta» va al final y aparte: es la única que destruye, y aquí sólo abre
 * [CancelOrderSheet].
 */
@Composable
private fun TableOrderOverflowMenu(
    motivos: MotivosDelMenu,
    conAsientos: Boolean,
    onEditDetailsClick: () -> Unit,
    onSplitClick: () -> Unit,
    onSplitBySeatClick: () -> Unit,
    onCompClick: () -> Unit,
    onMoveClick: () -> Unit,
    onMergeClick: () -> Unit,
    onCancelClick: () -> Unit,
    onAssignClick: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val alElegir = { accion: () -> Unit -> { expanded = false; accion() } }
    IconButton(onClick = { expanded = true }) {
        Icon(Icons.Default.MoreVert, contentDescription = "Más acciones")
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.sinDobleToque()) {
        ImmersiveSystemUiEffect()
        OpcionDelMenu("Nombre y personas", Icons.Default.Edit, motivos.cambiar, alElegir(onEditDetailsClick))
        OpcionDelMenu("Separar cuenta", Icons.AutoMirrored.Filled.CallSplit, motivos.separar, alElegir(onSplitClick))
        if (conAsientos) OpcionDelMenu("Separar por asiento", Icons.Default.EventSeat, motivos.separar, alElegir(onSplitBySeatClick))
        OpcionDelMenu("Cortesía", Icons.Default.CardGiftcard, motivos.cortesia, alElegir(onCompClick))
        OpcionDelMenu("Mover a otra mesa", Icons.Default.SwapHoriz, motivos.cambiar, alElegir(onMoveClick))
        OpcionDelMenu("Juntar cuentas", Icons.AutoMirrored.Filled.CallMerge, motivos.juntar, alElegir(onMergeClick))
        OpcionDelMenu("Cambiar mesero", Icons.Default.AssignmentInd, motivos.cambiar, alElegir(onAssignClick))
        HorizontalDivider()
        OpcionDelMenu("Cancelar cuenta", Icons.Default.Cancel, motivos.cancelar, alElegir(onCancelClick), peligro = true)
    }
}

/** Una acción de ⋮: apagada dice por qué, y en rojo sólo si de verdad se puede tocar. */
@Composable
private fun OpcionDelMenu(texto: String, icono: ImageVector, motivo: String?, onClick: () -> Unit, peligro: Boolean = false) {
    val color = if (peligro && motivo == null) MaterialTheme.colorScheme.error else LocalContentColor.current
    DropdownMenuItem(
        text = {
            // Con la letra grande, dos opciones con su motivo se leían como un solo párrafo.
            Column(Modifier.padding(vertical = Spacing.Space1)) {
                Text(texto, color = if (peligro && motivo == null) color else Color.Unspecified)
                motivo?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        leadingIcon = { Icon(icono, contentDescription = null, tint = if (peligro && motivo == null) color else LocalContentColor.current) },
        enabled = motivo == null,
        onClick = onClick,
    )
}

/** El renglón de arriba de los botones: por qué todavía no se puede cobrar, o que el envío lento sigue vivo. */
internal fun avisoDelPie(
    hayPorEnviar: Boolean,
    enviando: Boolean,
    tarda: Boolean,
    puedeEditar: Boolean,
    sePuedeCobrar: Boolean,
    motivoSinPagar: String?,
): String? = when {
    enviando -> "Sigue enviando la ronda… no vuelvas a tocar".takeIf { tarda }
    !sePuedeCobrar -> motivoSinPagar
    !hayPorEnviar -> null
    puedeEditar -> "Para cobrar, primero envía o quita lo nuevo."
    else -> "Otro mesero dejó productos sin enviar: todavía no se puede cobrar."
}

/**
 * Un solo botón fuerte, el del paso que sigue: con algo nuevo, «Enviar ronda»; sin nada nuevo, «Cobrar»; en una cuenta vacía, «Agregar
 * productos». En la de otro mesero que tampoco se cobra aquí no hay pie: el aviso de arriba ya dice que sólo se ve.
 */
@Composable
private fun TableOrderBottomBar(
    pendingCount: Int,
    pendingTotal: BigDecimal,
    isSending: Boolean,
    sendTakingLong: Boolean,
    puedeEditar: Boolean,
    /** La cuenta todavía no llega: el lugar de «Cobrar» se aparta para que los botones no se muevan bajo el dedo. */
    cargando: Boolean,
    canCheckout: Boolean,
    checkTotal: BigDecimal?,
    /** Una ronda de esta terminal todavía no sube: [checkTotal] no la incluye. */
    faltaPorSubir: Boolean,
    /** D86: por qué una mesa abierta sin red todavía no se puede pagar aquí. */
    motivoSinPagar: String? = null,
    onAddProducts: () -> Unit,
    onSendRound: () -> Unit,
    onNavigateToCheckout: () -> Unit,
) {
    val aviso = avisoDelPie(pendingCount > 0, isSending, sendTakingLong, puedeEditar, canCheckout, motivoSinPagar)
    if (!puedeEditar && !canCheckout && pendingCount == 0 && aviso == null) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        HorizontalDivider()
        Column(
            modifier = Modifier.padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
        ) {
            aviso?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier.height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(Spacing.Space3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pendingCount > 0) {
                    FilledIconButton(
                        onClick = onAddProducts,
                        enabled = puedeEditar,
                        modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Agregar productos")
                    }
                    AvoqadoButton(
                        text = "Enviar ronda · ${pesos(pendingTotal)}",
                        onClick = onSendRound,
                        enabled = puedeEditar && !isSending,
                        loading = isSending,
                        modifier = Modifier.weight(1f).sinToquesDeAntes(puedeEditar && !isSending),
                    )
                } else {
                    if (puedeEditar && !canCheckout && !cargando) {
                        AvoqadoButton(text = "Agregar productos", onClick = onAddProducts, icon = Icons.Default.Add, modifier = Modifier.weight(1f))
                    } else if (puedeEditar) {
                        // Sin peso: primero cabe su palabra completa. Con la letra grande del aparato se partía («Agrega / r»).
                        AvoqadoSecondaryButton(text = "Agregar", onClick = onAddProducts, icon = Icons.Default.Add, modifier = Modifier.fillMaxHeight())
                    }
                    if (canCheckout) {
                        AvoqadoButton(
                            text = textoDeCobrarLaCuenta(checkTotal ?: BigDecimal.ZERO, faltaPorSubir),
                            onClick = onNavigateToCheckout,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    } else if (cargando) {
                        AvoqadoButton(text = "Cobrar", onClick = {}, loading = true, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Otro aparato ya la cobró, la juntó o la canceló (lo dice la franja de arriba): aquí sólo queda regresar. */
@Composable
private fun PieDeCuentaCerrada(onVolver: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        AvoqadoButton(
            text = "Volver a Mesas",
            onClick = onVolver,
            fullWidth = true,
            modifier = Modifier.padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
        )
    }
}

/** Con algo por subir el importe no es el de verdad: no se promete. En $0.00 sólo llega la cuenta regalada completa: no se cobra, se cierra. */
internal fun textoDeCobrarLaCuenta(porCobrar: BigDecimal, faltaPorSubir: Boolean): String = when {
    faltaPorSubir -> "Cobrar"
    porCobrar.signum() > 0 -> "Cobrar ${pesos(porCobrar)}"
    else -> "Cerrar cuenta"
}

/** "Ronda 3" (más reciente) → "Ronda 1" (primera) — o la hora si se puede parsear. */
internal fun roundLabel(sentAt: String?, roundNumber: Int, zona: java.time.ZoneId): String {
    val time = sentAt?.let { raw ->
        runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(zona).format(DateTimeFormatter.ofPattern("HH:mm")) }.getOrNull()
    }
    return if (time != null) "Ronda $roundNumber · $time" else "Ronda $roundNumber"
}

/**
 * Qué debe pintar el cuerpo de [TableOrderScreenContent] — extraído a función
 * pura (`internal`, sin Compose) para poder probarlo con un JUnit normal, ver
 * `TableOrderScreenStateTest`.
 *
 * 🔴 Bug real (Mesa M1, `cmsds40wp000cc9ixmm8u71f4`): antes de esto el `when`
 * solo distinguía LOADING vs "todo lo demás" — un [checkLoadFailed] (la
 * carga inicial de la cuenta falló, típico blip de red en el WiFi del local)
 * caía en el mismo "todo lo demás" que una cuenta genuinamente vacía, así
 * que el mesero veía "Todavía no hay nada en esta cuenta" sobre una cuenta
 * con 3 artículos y $199.00 reales en el server. `LOAD_FAILED` es su propia
 * rama — nunca se disfraza de cuenta vacía.
 */
internal enum class TableOrderBodyState { LOADING, LOAD_FAILED, CONTENT }

/**
 * @param hasPendingOrQueuedLines `true` si hay algo en el carrito local
 *   (pendiente de enviar o encolado sin red) — datos que viven INDEPENDIENTES
 *   de si el GET de la cuenta funcionó. Sin este parámetro, LOAD_FAILED podía
 *   tapar el carrito de un mesero que agregó productos ANTES de que la carga
 *   inicial fallara: el peor momento posible para esconderle lo que ya
 *   tecleó. La pantalla de "no se pudo cargar" es el último recurso — solo
 *   cuando literalmente no hay nada más que mostrar. Y lo mismo «Cargando cuenta…» (hz:9a3fa1e1:D4, en la N86): con el servidor
 *   colgado tapaba más de dos minutos la ronda recién mandada, una relectura tras otra.
 * @param sinConexion ya se sabe que el SERVIDOR no contesta: la lectura tarda ~1 min en vencer y no se dice «Cargando cuenta…».
 */
internal fun resolveTableOrderBodyState(
    isLoadingCheck: Boolean,
    check: OrderDetail?,
    checkLoadFailed: Boolean,
    isProvisional: Boolean,
    hasPendingOrQueuedLines: Boolean,
    sinConexion: Boolean = false,
): TableOrderBodyState = when {
    isLoadingCheck && check == null && !isProvisional && !hasPendingOrQueuedLines ->
        if (sinConexion) TableOrderBodyState.LOAD_FAILED else TableOrderBodyState.LOADING
    // Solo mientras no hay NINGÚN cheque cargado NI nada local que mostrar —
    // ver KDoc de TableOrderViewModel.checkLoadFailed: un refresh fallido
    // sobre una cuenta YA visible (o sobre un carrito con algo dentro) nunca
    // la reemplaza por esta pantalla.
    checkLoadFailed && check == null && !hasPendingOrQueuedLines -> TableOrderBodyState.LOAD_FAILED
    else -> TableOrderBodyState.CONTENT
}

/**
 * Si «Separar por asiento» sale en ⋮ — extraído a función pura
 * (`internal`, sin Compose) por el mismo motivo que [resolveTableOrderBodyState],
 * ver `TableOrderScreenStateTest`.
 *
 * Paridad Android 2026-08-06 (`paridad-android-tpv.md`, Hallazgo #1): la TPV
 * NUNCA manda `seat` al agregar items (ni el cliente lo captura, ni el
 * server lo acepta en `addOrderItemsSchema` — ver KDoc de
 * `TablesRepository.splitOrderBySeat`), así que una cuenta armada
 * ÍNTEGRAMENTE en esta terminal SIEMPRE tiene 0 items con `seat` y el server
 * SIEMPRE rechazaría con "se necesitan al menos dos puestos" — un botón que
 * siempre falla es peor que no tenerlo. Sólo sale si la cuenta YA trae
 * productos de DOS asientos distintos (típicamente porque llegó de
 * Android/iOS, que SÍ los asignan): con uno solo el server también la
 * rechaza (hz:9a3fa1e1:D4).
 */
internal fun splitBySeatEnabled(readOnly: Boolean, hasSentItems: Boolean, check: OrderDetail?): Boolean =
    !readOnly && hasSentItems && check?.items.orEmpty().mapNotNull { it.seat }.distinct().size >= 2

/**
 * ¿Se PINTA el botón "Pagar"? — la condición literal del `if (canCheckout)` de
 * [TableOrderBottomBar], extraída a función pura (`internal`, sin Compose) para
 * poder atarla a un JUnit normal, mismo criterio que [splitBySeatEnabled].
 *
 * 🔴 DINERO, y el bug era exactamente esto: el primer parámetro tiene que ser
 * el candado de COBRO ([TableOrderViewModel.readOnlyForPayment]), no el de
 * editar. Con la propiedad de mesa encendida, un CASHIER —que el server SÍ
 * autoriza vía `tables:pay-any`— abría la mesa de un mesero y el botón no
 * existía. La llamada nunca salía, así que no había 403 ni rastro en el log del
 * server: sólo un cajero parado frente a un cliente.
 *
 * Una cuenta sin nada enviado a cocina no tiene contra qué cobrar. Una sesión provisional (mesa abierta sin red en ESTA
 * terminal) se paga con [saldoProvisional] —lo que esta terminal le mandó menos lo que ya cobró, D86—; sin ese saldo
 * (`null`: no se pudo asegurar) no se pinta.
 *
 * Probado por `CobrarMesaAjenaTest` y `TableOrderScreenStateTest`.
 */
/**
 * D89 (PAX, 16-nov): lo que dice «Pagar · $X» es lo que FALTA, igual que «Restante» de «Cobrar»
 * (`TableCheckoutViewModel.loadCheck`: `amountLeft ?: total`). Antes era el TOTAL de la cuenta: una mesa de $118 con un abono
 * de $40 decía $78 sin red (saldo sin red, D86) y $118 con red. Una mesa abierta sin red AQUÍ sigue con su saldo sin red.
 */
internal fun montoDePagar(
    isProvisional: Boolean,
    check: OrderDetail?,
    saldoProvisional: BigDecimal?,
    /** hz:80ad6cb1:D2 (paso B): el efectivo de esta terminal que la cuenta todavía no cuenta (el de una mesa abierta aquí ya va en su saldo). */
    porConfirmar: BigDecimal = BigDecimal.ZERO,
): BigDecimal? =
    // hz:80ad6cb1:D2 (Codex r1 #2): el mismo saldo que «Cobrar»: una cuenta anulada o cobrada en otro aparato ya no debe nada.
    if (isProvisional) saldoProvisional else check?.let { (saldoDeLaCuenta(it) - porConfirmar).max(BigDecimal.ZERO) }

/**
 * hz:80ad6cb1:D2: la cuenta cuyo desglose (Subtotal, descuentos, cargos, Total) enseña «Ver cuenta». Sólo una del SERVIDOR, viva y con
 * algo enviado: una mesa abierta sin red aquí no trae esos números (los pone el SERVIDOR), una vacía no tiene qué desglosar, y una anulada
 * o cobrada en otro aparato conserva importes que ya no se deben (Codex r1 #2).
 */
internal fun resumenDeVerCuenta(check: OrderDetail?, isProvisional: Boolean): OrderDetail? =
    check?.takeIf { !isProvisional && it.items.isNotEmpty() && !it.anulada() && !it.cobrada() }

internal fun checkoutButtonVisible(
    readOnlyForPayment: Boolean,
    isProvisional: Boolean,
    checkTotal: BigDecimal?,
    saldoProvisional: BigDecimal? = null,
    /** hz:f0b1dac7:D1: la cuenta regalada completa ([regaladaCompleta]) también va a «Cobrar», donde se cierra en $0.00 (como ANDROID). */
    regaladaCompleta: Boolean = false,
    /** hz:80ad6cb1:D2 (Codex r2 #1): anulada o cobrada en otro aparato: ya no hay qué pagar, aunque conserve su total. */
    cerrada: Boolean = false,
): Boolean = !readOnlyForPayment && !cerrada &&
    ((!isProvisional && regaladaCompleta) ||
        (if (isProvisional) saldoProvisional else checkTotal).let { (it ?: BigDecimal.ZERO) > BigDecimal.ZERO })

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — vacía")
@Composable
private fun TableOrderScreenEmptyPreview() {
    AvoqadoTheme {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "5", orderId = "order-1"),
            check = OrderDetail(id = "order-1"),
            isLoadingCheck = false,
            checkLoadFailed = false,
            isSending = false,
            sendTakingLong = false,
            pendingLines = emptyList(),
            queuedLines = emptyList(),
            readOnly = false,
            readOnlyForPayment = false,
            lockOwnerName = null,
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onAddProducts = {},
            onSendRound = {},
            onRetryLoad = {},
            onNavigateToCheckout = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — de otro mesero, sólo para ver")
@Composable
private fun TableOrderScreenFullPreview() {
    AvoqadoTheme {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "12", orderId = "order-1", total = BigDecimal("845.50")),
            check = OrderDetail(
                id = "order-1",
                total = BigDecimal("845.50"),
                servedBy = com.jaac.avoqado_tpv.features.tables.domain.model.OrderStaffSummary(id = "w1", firstName = "Fátima", lastName = "Flores"),
                items = listOf(
                    OrderDetailItem(id = "i1", productName = "Café americano", quantity = 2, unitPrice = BigDecimal("45.00"), total = BigDecimal("90.00"), sentToKitchenAt = "2026-07-29T10:00:00Z"),
                    OrderDetailItem(id = "i2", productName = "Croissant", quantity = 1, unitPrice = BigDecimal("55.00"), total = BigDecimal("55.00"), sentToKitchenAt = "2026-07-29T10:00:00Z", isCortesia = true),
                ),
            ),
            isLoadingCheck = false,
            checkLoadFailed = false,
            isSending = false,
            sendTakingLong = false,
            pendingLines = listOf(PendingRoundCart.Line(productId = "p1", name = "Agua mineral", unitPrice = BigDecimal("30.00"), quantity = 2)),
            queuedLines = listOf(PendingRoundCart.Line(productId = "p2", name = "Ensalada", unitPrice = BigDecimal("120.00"), quantity = 1)),
            readOnly = true,
            readOnlyForPayment = true,
            lockOwnerName = "Fátima Flores",
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onAddProducts = {},
            onSendRound = {},
            onRetryLoad = {},
            onNavigateToCheckout = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — con una ronda por enviar")
@Composable
private fun TableOrderScreenPorEnviarPreview() {
    AvoqadoTheme {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "M1", areaName = "Barra", orderId = "order-1", total = BigDecimal("129.00")),
            check = OrderDetail(
                id = "order-1",
                subtotal = BigDecimal("129.00"),
                total = BigDecimal("129.00"),
                covers = 2,
                servedBy = com.jaac.avoqado_tpv.features.tables.domain.model.OrderStaffSummary(id = "w1", firstName = "María", lastName = "González"),
                items = listOf(
                    OrderDetailItem(id = "i1", productName = "Alitas Buffalo", quantity = 1, unitPrice = BigDecimal("129.00"), total = BigDecimal("129.00"), sentToKitchenAt = "2026-12-22T21:00:00Z"),
                ),
            ),
            isLoadingCheck = false,
            checkLoadFailed = false,
            isSending = false,
            sendTakingLong = false,
            pendingLines = listOf(
                PendingRoundCart.Line(
                    productId = "p1", name = "Agua mineral", unitPrice = BigDecimal("30.00"), quantity = 2,
                    automatico = AutomaticoDelRenglon("r1", "Hora feliz", 20.0, firma = "", agregadoEn = ""),
                ),
                PendingRoundCart.Line(
                    productId = "p2",
                    name = "Hamburguesa Clásica con queso y tocino",
                    unitPrice = BigDecimal("149.00"),
                    modifiers = listOf(PendingRoundCart.Modifier("m1", "Término medio"), PendingRoundCart.Modifier("m2", "Papas a la francesa")),
                ),
            ),
            queuedLines = emptyList(),
            readOnly = false,
            readOnlyForPayment = false,
            lockOwnerName = null,
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onAddProducts = {},
            onSendRound = {},
            onRetryLoad = {},
            onNavigateToCheckout = {},
        )
    }
}

/** hz:80ad6cb1:D2: la cuenta con dos descuentos que no cuadraba con sus productos ($85.00 → «Pagar · $71.50»), en la PAX. */
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "PAX 360×640 — Ver cuenta con descuentos")
@Composable
private fun TableOrderScreenConDescuentosPreview() {
    AvoqadoTheme {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "M1", orderId = "order-1", total = BigDecimal("71.50")),
            check = OrderDetail(
                id = "order-1",
                subtotal = BigDecimal("85.00"),
                discountAmount = BigDecimal("13.50"),
                total = BigDecimal("71.50"),
                amountLeft = BigDecimal("71.50"),
                items = listOf(
                    OrderDetailItem(id = "i1", productName = "Tacos de pollo", quantity = 1, unitPrice = BigDecimal("55.00"), total = BigDecimal("55.00"), sentToKitchenAt = "2026-12-12T09:22:00Z"),
                    OrderDetailItem(id = "i2", productName = "Agua de jamaica", quantity = 1, unitPrice = BigDecimal("30.00"), total = BigDecimal("30.00"), sentToKitchenAt = "2026-12-12T09:22:00Z"),
                ),
                orderDiscounts = listOf(
                    OrderDiscountLine(id = "d1", name = "Hora feliz", amount = BigDecimal("5.00"), itemId = "i1"),
                    OrderDiscountLine(id = "d2", name = "10 % de la casa", amount = BigDecimal("8.50")),
                ),
            ),
            isLoadingCheck = false,
            checkLoadFailed = false,
            isSending = false,
            sendTakingLong = false,
            pendingLines = emptyList(),
            queuedLines = emptyList(),
            readOnly = false,
            readOnlyForPayment = false,
            lockOwnerName = null,
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onAddProducts = {},
            onSendRound = {},
            onRetryLoad = {},
            onNavigateToCheckout = {},
        )
    }
}

/**
 * 🔴 El caso que estaba roto: el CAJERO en la mesa de un mesero. La propiedad
 * de mesa está ENCENDIDA (banner "solo lectura", nada de editar) **y aun así
 * el botón "Pagar" tiene que verse** — el server ya lo autoriza con
 * `tables:pay-any`. Compárese con [TableOrderScreenFullPreview], que es el
 * MISMO estado para un mesero sin ese permiso y ahí sí lo esconde.
 */
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — de otro mesero, y se puede cobrar")
@Composable
private fun TableOrderScreenCashierCanPayPreview() {
    AvoqadoTheme {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "12", orderId = "order-1", total = BigDecimal("845.50")),
            check = OrderDetail(
                id = "order-1",
                total = BigDecimal("845.50"),
                servedBy = com.jaac.avoqado_tpv.features.tables.domain.model.OrderStaffSummary(id = "w1", firstName = "Fátima", lastName = "Flores"),
                items = listOf(
                    OrderDetailItem(id = "i1", productName = "Café americano", quantity = 2, unitPrice = BigDecimal("45.00"), total = BigDecimal("90.00"), sentToKitchenAt = "2026-07-29T10:00:00Z"),
                ),
            ),
            isLoadingCheck = false,
            checkLoadFailed = false,
            isSending = false,
            sendTakingLong = false,
            pendingLines = emptyList(),
            queuedLines = emptyList(),
            readOnly = true,
            readOnlyForPayment = false,
            lockOwnerName = "Fátima Flores",
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onAddProducts = {},
            onSendRound = {},
            onRetryLoad = {},
            onNavigateToCheckout = {},
        )
    }
}

/** D16: la cuenta que otra caja cobró, con el aviso de la ronda que cayó en una cuenta aparte (N86, 16-nov). */
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "PAX A910S — D16 ronda en cuenta aparte")
@Composable
private fun TableOrderScreenCuentaApartePreview() {
    AvoqadoTheme {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "M5", areaName = "Barra", orderId = "O1", total = BigDecimal("25.00")),
            check = OrderDetail(
                id = "O1",
                total = BigDecimal("25.00"),
                amountLeft = BigDecimal.ZERO,
                paymentStatus = "PAID",
                items = listOf(OrderDetailItem(id = "i1", productName = "Coca-Cola 600ml", quantity = 1, unitPrice = BigDecimal("25.00"), total = BigDecimal("25.00"), sentToKitchenAt = "2026-11-16T23:45:00Z")),
            ),
            isLoadingCheck = false,
            checkLoadFailed = false,
            isSending = false,
            sendTakingLong = false,
            pendingLines = emptyList(),
            queuedLines = emptyList(),
            readOnly = false,
            readOnlyForPayment = false,
            lockOwnerName = null,
            cuentaAparte = AvisoDeCuentaAparte(orderId = "O2", texto = textoDeCuentaAparte(BigDecimal("89.00"))),
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onAddProducts = {},
            onSendRound = {},
            onRetryLoad = {},
            onNavigateToCheckout = {},
        )
    }
}

/**
 * Repro exacta de la Mesa M1 (`cmsds40wp000cc9ixmm8u71f4`) — la carga inicial
 * falló y NUNCA hubo un cheque en memoria. Debe verse claramente DISTINTA de
 * [TableOrderScreenEmptyPreview] — nunca "Todavía no hay nada en esta
 * cuenta".
 */
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — falló la carga inicial (Mesa M1)")
@Composable
private fun TableOrderScreenLoadFailedPreview() {
    AvoqadoTheme {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "1", tableNumber = "1", orderId = "cmsds40wp000cc9ixmm8u71f4", total = BigDecimal("199.00")),
            check = null,
            isLoadingCheck = false,
            checkLoadFailed = true,
            isSending = false,
            sendTakingLong = false,
            pendingLines = emptyList(),
            queuedLines = emptyList(),
            readOnly = false,
            readOnlyForPayment = false,
            lockOwnerName = null,
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onAddProducts = {},
            onSendRound = {},
            onRetryLoad = {},
            onNavigateToCheckout = {},
        )
    }
}

/** Lo que se alcanza a leer en los 4 segundos de un aviso corto. */
private const val AVISO_CORTO = 60

/** Un aviso de Mesas. El porqué de un rechazo, en tres renglones, se iba a los 4 segundos (N86, 23-dic): el largo dura 10 y lo quita el que sigue. */
internal suspend fun SnackbarHostState.avisar(texto: String) {
    currentSnackbarData?.takeIf { it.visuals.duration == SnackbarDuration.Long }?.dismiss()
    showSnackbar(texto, duration = if (texto.length > AVISO_CORTO) SnackbarDuration.Long else SnackbarDuration.Short)
}
