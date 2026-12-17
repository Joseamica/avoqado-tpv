package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TableRestaurant
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoFullScreenLoading
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoPullToRefresh
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveSizes
import com.jaac.avoqado_tpv.core.presentation.components.ScreenProfile
import com.jaac.avoqado_tpv.core.presentation.components.rememberResponsiveSizes
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.tables.domain.EsperaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.TiempoEnMesa
import com.jaac.avoqado_tpv.features.tables.domain.espera
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement
import kotlinx.coroutines.delay

/**
 * Mesas — plano en vivo (Plan C, Task 6). Toggle canvas ⇄ lista EN la misma
 * pantalla (requisito explícito del founder). El canvas es de SOLO LECTURA
 * en la TPV — nada de `detectDragGestures`; editar el plano vive en el
 * dashboard (regla dura del plan, §"En la TPV el canvas NO se edita").
 *
 * Offline-first de lectura: si el refresco falla pero ya había un plano
 * cargado, [TablesViewModel] sigue mostrando ese plano
 * ([TablesUiState.isOffline]) — esta pantalla nunca reemplaza un plano
 * funcionando con una pantalla de error.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TablesScreen(
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {},
    onNavigateToTableOrder: () -> Unit = {},
    /** hz:d9cc7052:D2: «Cobrar» de la ventana de la mesa, directo a «Cobrar mesa». */
    onNavigateToTableCheckout: () -> Unit = {},
    viewModel: TablesViewModel = hiltViewModel(),
) {
    val sizes = rememberResponsiveSizes()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val viewMode by viewModel.viewMode.collectAsStateWithLifecycle()
    val isOpeningTable by viewModel.isOpeningTable.collectAsStateWithLifecycle()
    val openTableError by viewModel.openTableError.collectAsStateWithLifecycle()
    // hz:d9cc7052:D2: una sola hora para el plano, la lista y la ventana.
    val tiempo by viewModel.tiempoEnMesa.collectAsStateWithLifecycle()
    val hora = rememberHoraDelPlano(tiempo)
    val esperaDe = { mesa: DiningTable -> mesa.espera(tiempo.ajuste, hora) }

    LaunchedEffect(sizes.screenProfile) {
        viewModel.initialize(sizes.screenProfile)
    }

    var selectedTable by remember { mutableStateOf<DiningTable?>(null) }
    var showQuarantineSheet by remember { mutableStateOf(false) }

    TablesScreenContent(
        modifier = modifier,
        sizes = sizes,
        uiState = uiState,
        viewMode = viewMode,
        onNavigateBack = onNavigateBack,
        onViewModeChange = viewModel::setViewMode,
        onAreaFilterChange = viewModel::setAreaFilter,
        onRetry = viewModel::refresh,
        onTableClick = {
            viewModel.clearOpenTableError()
            selectedTable = it
        },
        esperaDe = esperaDe,
        onQuarantineClick = { showQuarantineSheet = true },
    )

    // Cuarentena visible (Plan C, Task 9) — badge en la topbar de
    // TablesScreenContent abre esto. Al cerrar se refresca el plano (que ya
    // recalcula el conteo del badge, ver TablesViewModel.refreshQuarantineCount)
    // para que descartar un rechazo lo quite del badge sin esperar al próximo
    // socket event.
    if (showQuarantineSheet) {
        QuarantineSheet(
            onDismiss = {
                showQuarantineSheet = false
                viewModel.refresh()
            },
        )
    }

    // La hoja pinta la mesa del plano VIGENTE (Codex r1 #1, D85): si la cola sube mientras está abierta y el SERVIDOR deja
    // aparte la cuenta de la terminal, aparece ahí mismo sin cerrarla y abrirla otra vez. Si la mesa sale del plano (una
    // archivada que sólo se veía por una cuenta que se movió, Codex r2 #1), la hoja se cierra: no se revive la copia.
    val mesaDeLaHoja = selectedTable?.let { copia ->
        // hz:518a5782:D7 (Codex r1 #1): una lista vacía YA LEÍDA (el DUEÑO quitó la última mesa) también cierra la hoja; sólo
        // mientras carga se conserva la copia.
        if (uiState.tables.isEmpty() && uiState.isLoading) copia else uiState.tables.firstOrNull { it.id == copia.id }
    }
    LaunchedEffect(selectedTable, mesaDeLaHoja) {
        if (selectedTable != null && mesaDeLaHoja == null) selectedTable = null
    }
    mesaDeLaHoja?.let { table ->
        // hz:d9cc7052:D2: con varias cuentas, cada renglón abre la suya, como hoy.
        val cuentaPorCobrar = viewModel.cuentaPorCobrar(table)
        val servidorContesta by viewModel.servidorContesta.collectAsStateWithLifecycle()
        val importeAlDia by produceState(false, cuentaPorCobrar, uiState, servidorContesta) {
            if (cuentaPorCobrar == null) value = false else viewModel.importeAlDiaEnVivo(cuentaPorCobrar).collect { value = it }
        }
        TableSheet(
            table = table,
            isMySession = table.id == uiState.activeSessionTableId,
            onDismiss = { selectedTable = null },
            espera = esperaDe(table),
            isOpening = isOpeningTable,
            openError = openTableError,
            onOpenTable = { covers ->
                viewModel.openTableAndOrder(table, covers) {
                    selectedTable = null
                    onNavigateToTableOrder()
                }
            },
            // `selectedTable` ya vacía = otro botón de esta ventana abrió primero (Codex código r1 #3): no se reinicia la sesión.
            onViewCheck = { cuenta ->
                if (selectedTable != null) viewModel.viewExistingCheck(table, cuenta) {
                    selectedTable = null
                    onNavigateToTableOrder()
                }
            },
            onVerCuentaTrasladada = { saliendo ->
                if (selectedTable != null) viewModel.verCuentaTrasladada(saliendo) {
                    selectedTable = null
                    onNavigateToTableOrder()
                }
            },
            textoDeCobrar = cuentaPorCobrar?.textoDeCobrar(importeAlDia),
            onCobrar = {
                if (selectedTable != null && cuentaPorCobrar != null) viewModel.cobrarDesdeLaMesa(table, cuentaPorCobrar) {
                    selectedTable = null
                    onNavigateToTableCheckout()
                }
            },
        )
    }
}

/**
 * hz:d9cc7052:D2: la hora (del SERVIDOR) con que se cuenta lo que lleva cada mesa. Avanza sola cada 30 s, también sin red. Se vuelve a leer
 * en el momento con un [tiempo] nuevo (el DUEÑO cambió los minutos) y al regresar a la pantalla o despertar la terminal.
 */
@Composable
private fun rememberHoraDelPlano(tiempo: TiempoEnMesa): Long {
    val dueno = LocalLifecycleOwner.current
    val hora by produceState(tiempo.horaMs(), tiempo, dueno) {
        dueno.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = tiempo.horaMs()
                delay(30_000)
            }
        }
    }
    return hora
}

@Composable
private fun TablesScreenContent(
    modifier: Modifier = Modifier,
    sizes: ResponsiveSizes,
    uiState: TablesUiState,
    viewMode: TableViewMode,
    onNavigateBack: () -> Unit,
    onViewModeChange: (TableViewMode) -> Unit,
    onAreaFilterChange: (String?) -> Unit,
    onRetry: () -> Unit,
    onTableClick: (DiningTable) -> Unit,
    onQuarantineClick: () -> Unit = {},
    esperaDe: (DiningTable) -> EsperaDeMesa? = { null },
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                AvoqadoTopBar(
                    title = "Mesas",
                    subtitle = tablesSubtitle(uiState.tables),
                    onNavigationClick = onNavigateBack,
                    actions = {
                        // Oculto con count=0 (QuarantineBadgeButton se auto-esconde) — nunca
                        // compite por espacio en NEXGO 480×480 cuando no hay nada que revisar.
                        QuarantineBadgeButton(count = uiState.quarantineCount, onClick = onQuarantineClick)
                        TableViewModeToggle(mode = viewMode, onChange = onViewModeChange)
                    },
                )
                if (uiState.isOffline || uiState.planAlDia) {
                    AvisoDelPlano(alDia = !uiState.isOffline, onRetry = onRetry)
                }
                if (viewMode == TableViewMode.LIST && uiState.areas.size > 1) {
                    AreaFilterRow(
                        areas = uiState.areas,
                        selectedAreaId = uiState.selectedAreaId,
                        onAreaSelected = onAreaFilterChange,
                    )
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        when {
            uiState.isLoading && uiState.tables.isEmpty() -> {
                AvoqadoFullScreenLoading(
                    message = "Cargando plano de mesas…",
                    modifier = Modifier.padding(padding),
                )
            }

            uiState.errorMessage != null && uiState.tables.isEmpty() -> {
                TablesErrorState(
                    message = uiState.errorMessage,
                    onRetry = onRetry,
                    modifier = Modifier.padding(padding),
                )
            }

            uiState.tables.isEmpty() -> {
                TablesEmptyState(modifier = Modifier.padding(padding))
            }

            viewMode == TableViewMode.CANVAS -> {
                // Pull-to-refresh: el mesero también puede pedir un refresco a
                // mano (además del debounce por socket) — mismo componente que
                // Reportes/Pagos/Turnos (AvoqadoPullToRefresh.kt), mismo lenguaje.
                AvoqadoPullToRefresh(
                    isRefreshing = uiState.isRefreshing,
                    onRefresh = onRetry,
                    modifier = Modifier.padding(padding),
                ) {
                    TableFloorCanvas(
                        tables = uiState.tables,
                        floorElements = uiState.floorElements,
                        activeSessionTableId = uiState.activeSessionTableId,
                        chipSize = sizes.tableChipSize(),
                        esperaDe = esperaDe,
                        onTableClick = onTableClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            else -> {
                AvoqadoPullToRefresh(
                    isRefreshing = uiState.isRefreshing,
                    onRefresh = onRetry,
                    modifier = Modifier.padding(padding),
                ) {
                    TableListView(
                        tables = uiState.tablesForSelectedArea(),
                        areas = uiState.areas,
                        selectedAreaId = uiState.selectedAreaId,
                        activeSessionTableId = uiState.activeSessionTableId,
                        esperaDe = esperaDe,
                        onTableClick = onTableClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

private fun tablesSubtitle(tables: List<DiningTable>): String? {
    if (tables.isEmpty()) return null
    val counts = tables.groupingBy { it.displayStatus() }.eachCount()
    val parts = buildList {
        counts[TableDisplayStatus.FREE]?.let { add("$it libre${if (it == 1) "" else "s"}") }
        counts[TableDisplayStatus.OCCUPIED]?.let { add("$it ocupada${if (it == 1) "" else "s"}") }
        counts[TableDisplayStatus.RESERVED]?.let { add("$it reservada${if (it == 1) "" else "s"}") }
        counts[TableDisplayStatus.NEEDS_ATTENTION]?.let { add("$it en atención") }
    }
    return parts.joinToString(" · ").takeIf { it.isNotBlank() }
}

private fun ResponsiveSizes.tableChipSize(): Dp = when (screenProfile) {
    ScreenProfile.CompactSquare, ScreenProfile.CompactPortrait -> 56.dp
    ScreenProfile.RegularPortrait -> 72.dp
}

// ══════════════════════════════════════════════════════════════════════
// TOGGLE — vive en la topbar, requisito explícito del founder
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun TableViewModeToggle(mode: TableViewMode, onChange: (TableViewMode) -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(2.dp),
    ) {
        ToggleSegment(
            selected = mode == TableViewMode.CANVAS,
            icon = Icons.Default.GridView,
            contentDescription = "Ver plano",
            onClick = { onChange(TableViewMode.CANVAS) },
        )
        ToggleSegment(
            selected = mode == TableViewMode.LIST,
            icon = Icons.AutoMirrored.Filled.ViewList,
            contentDescription = "Ver lista",
            onClick = { onChange(TableViewMode.LIST) },
        )
    }
}

@Composable
private fun ToggleSegment(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    // Container/onContainer, NUNCA primary/onPrimary crudo: en tema claro
    // AvoqadoGreen + blanco da ~2.5:1 de contraste (falla hasta el mínimo de
    // texto grande). El par container/onPrimaryContainer de Material 3 está
    // diseñado para AA garantizado en los dos temas — es el problema exacto
    // que ya mordió a este repo (1.96:1 → 16.17:1).
    val background = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) }
            .size(36.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(20.dp))
    }
}

// ══════════════════════════════════════════════════════════════════════
// OFFLINE BANNER — mismo lenguaje visual que ConnectionBanner.kt
// ══════════════════════════════════════════════════════════════════════

/**
 * Naranja «Mostrando el último plano guardado · Reintentar» mientras se ve una copia vieja; al volver, verde «Mesas actualizadas» sin botón
 * por 2 s ([TablesUiState.planAlDia], hz:518a5782:D8): al cambiar de color la lista no se mueve, y un toque que iba a «Reintentar»
 * cae en el aviso verde, que no hace nada. El naranja se mide siempre, también debajo del verde (invisible, con el botón apagado y
 * sin lectura en voz alta): los dos miden lo mismo con cualquier tamaño de letra (Codex D8 r1 #3: con letra grande «Reintentar»
 * ocupa dos renglones).
 */
@Composable
private fun AvisoDelPlano(alDia: Boolean, onRetry: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (alDia) MaterialTheme.avoqadoColors.statusSuccess else MaterialTheme.avoqadoColors.offlineOrange)
            // TalkBack lee el aviso cuando cambia, sin cortar lo que está leyendo (Codex D8 r2 #5).
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (alDia) 0f else 1f)
                .then(if (alDia) Modifier.clearAndSetSemantics {} else Modifier),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CloudOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.padding(start = Spacing.Space2))
                Text(
                    text = "Mostrando el último plano guardado",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
            }
            TextButton(onClick = onRetry, enabled = !alDia, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                Spacer(Modifier.padding(start = 4.dp))
                Text("Reintentar", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
            }
        }
        if (alDia) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.padding(start = Spacing.Space2))
                Text(
                    text = "Mesas actualizadas",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// AREA FILTER — mismo patrón que FloorPlanCanvasScreen.kt (legacy)
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun AreaFilterRow(
    areas: List<AreaSummary>,
    selectedAreaId: String?,
    onAreaSelected: (String?) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Spacing.Space4, vertical = Spacing.Space2),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Space2),
    ) {
        FilterChip(
            selected = selectedAreaId == null,
            onClick = { onAreaSelected(null) },
            label = { Text("Todas", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
        areas.forEach { area ->
            FilterChip(
                selected = selectedAreaId == area.id,
                onClick = { onAreaSelected(area.id) },
                label = { Text("${area.name} (${area.tableCount})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// CANVAS — solo lectura, coordenadas normalizadas 0–1 del server
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun TableFloorCanvas(
    tables: List<DiningTable>,
    floorElements: List<FloorElement>,
    activeSessionTableId: String?,
    chipSize: Dp,
    esperaDe: (DiningTable) -> EsperaDeMesa?,
    onTableClick: (DiningTable) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val positioned = remember(tables) { tables.filter { it.hasPosition } }
    val unpositioned = remember(tables) { tables.filter { !it.hasPosition } }

    Column(modifier = modifier) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(MaterialTheme.colorScheme.surface),
        ) {
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val chipPx = with(density) { chipSize.toPx() }

            Canvas(modifier = Modifier.fillMaxSize()) {
                floorElements.forEach { element -> drawFloorElementReadOnly(element, size.width, size.height) }
            }

            positioned.forEach { table ->
                val offsetXDp = with(density) { (table.positionX!! * widthPx - chipPx / 2f).toDp() }
                val offsetYDp = with(density) { (table.positionY!! * heightPx - chipPx / 2f).toDp() }
                Box(
                    modifier = Modifier.offset(x = offsetXDp, y = offsetYDp),
                ) {
                    // La ficha no crece con la letra del aparato: la letra llega hasta donde cabe, o el tiempo (el último renglón) quedaría fuera.
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = minOf(density.fontScale, chipSize / 56.dp))) {
                        TableChip(
                            table = table,
                            size = chipSize,
                            isMySession = table.id == activeSessionTableId,
                            espera = esperaDe(table),
                            onClick = { onTableClick(table) },
                        )
                    }
                }
            }
        }

        if (unpositioned.isNotEmpty()) {
            UnpositionedTablesNotice(count = unpositioned.size)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFloorElementReadOnly(
    element: FloorElement,
    canvasWidth: Float,
    canvasHeight: Float,
) {
    val color = element.color?.let {
        runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrDefault(Color(0xFF9E9E9E))
    } ?: Color(0xFF9E9E9E)
    val x = element.positionX * canvasWidth
    val y = element.positionY * canvasHeight

    when (element.type) {
        "WALL" -> {
            val endX = (element.endX ?: element.positionX) * canvasWidth
            val endY = (element.endY ?: element.positionY) * canvasHeight
            drawLine(color = color.copy(alpha = 0.6f), start = Offset(x, y), end = Offset(endX, endY), strokeWidth = 6f)
        }

        "BAR_COUNTER", "SERVICE_AREA", "DOOR" -> {
            val width = (element.width ?: 0.1f) * canvasWidth
            val height = (element.height ?: 0.1f) * canvasHeight
            drawRect(
                color = color.copy(alpha = 0.5f),
                topLeft = Offset(x, y),
                size = androidx.compose.ui.geometry.Size(width, height),
                style = Stroke(width = 4f),
            )
        }

        "LABEL" -> {
            // Las etiquetas de texto libre son decorativas; se omiten en el
            // canvas de solo-lectura de la TPV para no competir por espacio
            // con las mesas en pantallas chicas — el nombre del área ya se ve
            // en el filtro y en el sheet de cada mesa.
        }
    }
}

@Composable
private fun UnpositionedTablesNotice(count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = Spacing.Space4, vertical = Spacing.Space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Default.Place,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.padding(start = Spacing.Space2))
        Text(
            text = "$count mesa${if (count == 1) "" else "s"} sin ubicar en el plano · cámbiate a Lista para verla${if (count == 1) "" else "s"}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TableChip(
    table: DiningTable,
    size: Dp,
    isMySession: Boolean,
    espera: EsperaDeMesa?,
    onClick: () -> Unit,
) {
    val status = table.displayStatus()
    val colores = coloresDeMesa(status, espera?.nivel)
    val shape = if (table.shape == "ROUND") CircleShape else RoundedCornerShape(10.dp)

    Box(
        modifier = Modifier
            .size(size)
            // Halo de "tu mesa": aro extra en `primary`, independiente del
            // color de estado: una mesa con sesión activa siempre está OCCUPIED,
            // pero el halo la hace inconfundible de un vistazo entre el resto
            // de mesas ocupadas.
            .then(
                if (isMySession) {
                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                } else {
                    Modifier
                },
            )
            // 1 dp libre: dos mesas pegadas del mismo color no se ven como una sola, ni el halo se pierde en una mesa clara.
            .padding(if (isMySession) 3.dp else 1.dp)
            .clip(shape)
            .background(colores.relleno)
            .border(2.5.dp, colores.borde, shape)
            .pointerInput(table.id) { detectTapGestures(onTap = { onClick() }) },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = table.number,
                style = MaterialTheme.typography.titleSmall.copy(lineHeight = 16.sp),
                fontWeight = FontWeight.Bold,
                color = colores.letra,
                maxLines = 1,
            )
            // primaryCheck, NO currentOrder directo — ver KDoc de DiningTable.primaryCheck. Con más de una cuenta
            // (la que la terminal abrió sin red queda aparte, D85), «N cuentas», como en ANDROID: el total de una sola
            // escondía la otra.
            val primaryCheck = table.primaryCheck
            val cuentas = table.openChecks.size
            val importe = when {
                // hz:ad478f92:D3: una cuenta salió de aquí sin confirmar: dice a dónde se fue, también si queda otra (Codex B r2 #7).
                table.enTraslado -> table.avisoDeTraslado()?.replaceFirst(" ", "\n")
                status == TableDisplayStatus.OCCUPIED && cuentas > 1 -> "$cuentas cuentas"
                // hz:d9cc7052:D2: con un abono, lo que falta, en dos renglones (no caben en uno).
                status == TableDisplayStatus.OCCUPIED && primaryCheck != null && primaryCheck.diceRestante ->
                    "Restante\n${primaryCheck.porCobrarDisplay}"
                status == TableDisplayStatus.OCCUPIED && primaryCheck != null -> primaryCheck.porCobrarDisplay
                else -> "${table.capacity}p"
            }
            val textoChico = listOfNotNull(importe, espera?.texto).joinToString("\n")
            Text(
                text = textoChico,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = letraDeLaFicha(textoChico), lineHeight = 11.sp, letterSpacing = 0.sp),
                color = colores.letraChica,
                textAlign = TextAlign.Center,
                softWrap = false,
                // El renglón se dibuja completo aunque mida un pixel más que su caja: el último dígito nunca sale mordido.
                overflow = TextOverflow.Visible,
                maxLines = 3,
            )
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// LISTA — agrupada por área, modo primario en pantallas chicas
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun TableListView(
    tables: List<DiningTable>,
    areas: List<AreaSummary>,
    selectedAreaId: String?,
    activeSessionTableId: String?,
    esperaDe: (DiningTable) -> EsperaDeMesa?,
    onTableClick: (DiningTable) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Cuando ya hay un filtro de área activo (chip seleccionado arriba) la
    // lista es plana; sin filtro se agrupa por área con encabezado — así el
    // mesero no pierde el "dónde" al recorrer el salón completo.
    val grouped = remember(tables, selectedAreaId) {
        if (selectedAreaId != null) {
            mapOf<String, List<DiningTable>>("" to tables)
        } else {
            tables
                .groupBy { it.areaName?.takeIf { name -> name.isNotBlank() } ?: "Sin área" }
                .toSortedMap()
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = Spacing.Space4, vertical = Spacing.Space2),
        verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
    ) {
        grouped.forEach { (areaName, tablesInArea) ->
            if (areaName.isNotEmpty()) {
                item(key = "header-$areaName") {
                    Text(
                        text = areaName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.Space2, bottom = Spacing.Space1),
                    )
                }
            }
            items(tablesInArea, key = { it.id }) { table ->
                TableListRow(
                    table = table,
                    isMySession = table.id == activeSessionTableId,
                    espera = esperaDe(table),
                    onClick = { onTableClick(table) },
                )
            }
        }
        if (tables.isEmpty()) {
            item {
                Text(
                    text = "No hay mesas en esta área.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(Spacing.Space4),
                )
            }
        }
    }
}

@Composable
private fun TableListRow(table: DiningTable, isMySession: Boolean, espera: EsperaDeMesa?, onClick: () -> Unit) {
    val status = table.displayStatus()
    val colores = coloresDeMesa(status, espera?.nivel)
    // primaryCheck, NO currentOrder directo — ver KDoc de DiningTable.primaryCheck. Con varias cuentas (D85), la
    // fila dice cuántas y suma lo que debe la mesa entera.
    val primaryCheck = table.primaryCheck
    val cuentas = table.openChecks
    val varias = cuentas.size > 1
    // hz:ad478f92:D3: una cuenta que el plano todavía no trae (recién subida o abierta después del plano guardado) no dice cuántos lleva.
    val productos = if (cuentas.any { it.productosDisplay.isEmpty() }) null else cuentas.sumOf { it.itemCount }

    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colores.relleno, contentColor = colores.letra),
        border = BorderStroke(1.dp, colores.borde),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.TableRestaurant,
                contentDescription = null,
                tint = colores.letraChica,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.padding(start = Spacing.Space2))

            Column(modifier = Modifier.weight(1f).padding(end = Spacing.Space2)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = etiquetaDeMesa(table.number),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isMySession) {
                        Spacer(Modifier.padding(start = Spacing.Space2))
                        Text(
                            text = "· Tu mesa",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Groups,
                        contentDescription = null,
                        tint = colores.letraChica,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.padding(start = 2.dp))
                    Text(
                        // El tiempo va antes que los productos: si no cabe todo, lo que se corta son los productos.
                        text = listOfNotNull("${table.capacity}", espera?.texto).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colores.letraChica,
                    )
                    if (varias) {
                        Text(
                            text = " · ${cuentas.size} cuentas" + (productos?.let { " · $it producto${if (it == 1) "" else "s"}" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = colores.letraChica,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else primaryCheck?.productosDisplay?.takeIf { it.isNotEmpty() }?.let { productosDeLaCuenta ->
                        Text(
                            text = " · $productosDeLaCuenta",
                            style = MaterialTheme.typography.bodySmall,
                            color = colores.letraChica,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    // hz:d9cc7052:D2: con un abono, el importe de abajo es lo que falta. Sólo «Restante», como el plano:
                    // «Ocupada · Restante» partía «· Tu mesa» en dos renglones en la pantalla chica de la N86. Una cuenta que salió sin
                    // confirmar gana, como en el cuadrito (hz:ad478f92:D3, Codex B r3 #2).
                    text = if (table.enTraslado) table.avisoDeTraslado().orEmpty() else if (table.diceRestante) "Restante" else status.label(),
                    style = MaterialTheme.typography.labelMedium,
                    color = colores.letraChica,
                )
                if (cuentas.isNotEmpty()) {
                    Text(
                        text = table.openChecksTotalDisplay,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// ESTADOS: vacío / error
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun TablesEmptyState(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(Spacing.Space6)) {
            Icon(
                imageVector = Icons.Default.TableRestaurant,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(Spacing.Space2))
            Text(
                text = "Esta sucursal todavía no tiene mesas configuradas.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun TablesErrorState(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(Spacing.Space6)) {
            Icon(
                imageVector = Icons.Default.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(Spacing.Space2))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.Space4))
            TextButton(onClick = onRetry) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.padding(start = Spacing.Space1))
                Text("Reintentar")
            }
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

private val previewTables = listOf(
    DiningTable(id = "1", number = "1", capacity = 2, positionX = 0.2f, positionY = 0.25f, status = "AVAILABLE", areaName = "Terraza", areaId = "a1"),
    DiningTable(id = "2", number = "2", capacity = 4, positionX = 0.5f, positionY = 0.25f, status = "OCCUPIED", areaName = "Terraza", areaId = "a1"),
    DiningTable(id = "3", number = "3", capacity = 6, positionX = 0.8f, positionY = 0.25f, status = "RESERVED", areaName = "Salón", areaId = "a2"),
    DiningTable(id = "4", number = "4", capacity = 2, positionX = 0.35f, positionY = 0.65f, status = "CLEANING", areaName = "Salón", areaId = "a2"),
)

@Preview(showBackground = true, widthDp = 480, heightDp = 480, name = "Canvas — NEXGO 480×480")
@Composable
private fun TablesScreenCanvasNexgoPreview() {
    AvoqadoTheme {
        TablesScreenContent(
            sizes = ResponsiveSizes.calculate(480.dp, 480.dp),
            uiState = TablesUiState(isLoading = false, tables = previewTables),
            viewMode = TableViewMode.CANVAS,
            onNavigateBack = {},
            onViewModeChange = {},
            onAreaFilterChange = {},
            onRetry = {},
            onTableClick = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 600, heightDp = 1024, name = "Lista — PAX A80")
@Composable
private fun TablesScreenListPaxPreview() {
    AvoqadoTheme {
        TablesScreenContent(
            sizes = ResponsiveSizes.calculate(1024.dp, 600.dp),
            uiState = TablesUiState(isLoading = false, tables = previewTables, isOffline = true),
            viewMode = TableViewMode.LIST,
            onNavigateBack = {},
            onViewModeChange = {},
            onAreaFilterChange = {},
            onRetry = {},
            onTableClick = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Lista — PAX A910S, «Mesas actualizadas» (D8)")
@Composable
private fun TablesScreenPlanAlDiaPreview() {
    AvoqadoTheme {
        TablesScreenContent(
            sizes = ResponsiveSizes.calculate(640.dp, 360.dp),
            uiState = TablesUiState(isLoading = false, tables = previewTables, planAlDia = true),
            viewMode = TableViewMode.LIST,
            onNavigateBack = {},
            onViewModeChange = {},
            onAreaFilterChange = {},
            onRetry = {},
            onTableClick = {},
        )
    }
}
