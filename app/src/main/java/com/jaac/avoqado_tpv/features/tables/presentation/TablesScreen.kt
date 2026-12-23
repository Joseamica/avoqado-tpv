package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TableRestaurant
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoFullScreenLoading
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoPullToRefresh
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoSecondaryButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.components.rememberResponsiveSizes
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.FranjaNaranja
import com.jaac.avoqado_tpv.core.presentation.theme.FranjaVerde
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.EsperaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.NivelDeEspera
import com.jaac.avoqado_tpv.features.tables.domain.TiempoEnMesa
import com.jaac.avoqado_tpv.features.tables.domain.espera
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SIN_MESA
import com.jaac.avoqado_tpv.features.tables.domain.model.lugarLibre
import com.jaac.avoqado_tpv.features.tables.domain.model.personas
import com.jaac.avoqado_tpv.features.tables.domain.ordenDeMesas
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    /** hz:9a3fa1e1:D4: al abrir una mesa o con «Agregar productos», directo al menú (la cuenta queda detrás). */
    onNavigateToTableMenu: () -> Unit = {},
    /** hz:d9cc7052:D2: «Cobrar» de la ventana de la mesa, directo a «Cobrar mesa». */
    onNavigateToTableCheckout: () -> Unit = {},
    viewModel: TablesViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val viewMode by viewModel.viewMode.collectAsStateWithLifecycle()
    val avisaDelPlano by viewModel.avisaDelPlano.collectAsStateWithLifecycle()
    val isOpeningTable by viewModel.isOpeningTable.collectAsStateWithLifecycle()
    val openTableError by viewModel.openTableError.collectAsStateWithLifecycle()
    // hz:d9cc7052:D2: una sola hora para el plano, la lista y la ventana.
    val tiempo by viewModel.tiempoEnMesa.collectAsStateWithLifecycle()
    val hora = rememberHoraDelPlano(tiempo)
    val esperaDe = { mesa: DiningTable -> mesa.espera(tiempo.ajuste, hora) }

    val perfil = rememberResponsiveSizes().screenProfile
    LaunchedEffect(perfil) {
        viewModel.initialize(perfil)
    }

    var selectedTable by remember { mutableStateOf<DiningTable?>(null) }
    var showQuarantineSheet by remember { mutableStateOf(false) }
    val avisos = remember { SnackbarHostState() }
    AtrasDelAparato(onNavigateBack)

    TablesScreenContent(
        modifier = modifier,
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
        avisaDelPlano = avisaDelPlano,
        avisos = avisos,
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

    val mesaDeLaHoja = selectedTable?.let { mesaDeLaVentana(it, uiState, abriendo = isOpeningTable) }
    val alcance = rememberCoroutineScope()
    LaunchedEffect(selectedTable, mesaDeLaHoja) {
        val copia = selectedTable
        if (copia != null && mesaDeLaHoja == null) {
            selectedTable = null
            if (copia.hasOpenCheck) alcance.launch {
                avisos.showSnackbar(if (copia.isTabSlot) "Esa cuenta ya no está aquí." else "${etiquetaDeMesa(copia.number)} ya está libre.")
            }
        }
    }
    mesaDeLaHoja?.let { table ->
        // hz:d9cc7052:D2: con varias cuentas, cada renglón abre la suya, como hoy.
        val cuentaPorCobrar = viewModel.cuentaPorCobrar(table)
        val servidorContesta by viewModel.servidorContesta.collectAsStateWithLifecycle()
        val importeAlDia by produceState(false, cuentaPorCobrar, uiState, servidorContesta) {
            if (cuentaPorCobrar == null) value = false else viewModel.importeAlDiaEnVivo(cuentaPorCobrar).collect { value = it }
        }
        // Con mesas por mesero, la de otro: qué sí se puede hacer (con varias, lo dice cada una al abrirla).
        val ajena = table.openChecks.singleOrNull()?.takeIf { !viewModel.sePuedeAgregar(it) }
        // `selectedTable` ya vacía = otro botón de esta ventana abrió primero (Codex código r1 #3): no se reinicia la sesión.
        fun verCuenta(cuenta: OpenCheckSummary, alEntrar: () -> Unit) {
            if (selectedTable != null) viewModel.viewExistingCheck(table, cuenta) {
                selectedTable = null
                alEntrar()
            }
        }
        TableSheet(
            table = table,
            isMySession = table.id == uiState.activeSessionTableId,
            onDismiss = { selectedTable = null },
            espera = esperaDe(table),
            esperaDeLaCuenta = { it.espera(tiempo.ajuste, hora) },
            isOpening = isOpeningTable,
            openError = openTableError,
            onOpenTable = { covers, nombre ->
                if (selectedTable != null) selectedTable = table // «Abrir cuenta» pudo pasar al siguiente lugar: es éste el que se abre
                val abierta = selectedTable
                viewModel.openTableAndOrder(table, covers, nombre) { yaExistia ->
                    // Si cerró la ventana mientras abría, la mesa queda abierta en el plano y nadie lo mueve de donde está.
                    if (abierta != null && selectedTable == abierta) {
                        selectedTable = null
                        if (yaExistia) onNavigateToTableOrder() else onNavigateToTableMenu()
                    }
                }
            },
            onViewCheck = { verCuenta(it, onNavigateToTableOrder) },
            onAgregar = if (ajena == null) ({ verCuenta(it, onNavigateToTableMenu) }) else null,
            avisoAjena = ajena?.let { textoDeMesaAjena(it.waiterName, viewModel.sePuedeCobrar(it)) },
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
 * La ventana pinta la mesa del plano VIGENTE (Codex r1 #1, D85): si la cola sube mientras está abierta y el SERVIDOR deja aparte la
 * cuenta de la terminal, aparece ahí mismo sin cerrarla y abrirla otra vez. `null` = se cierra: la mesa salió del plano (una archivada
 * que sólo se veía por una cuenta que se movió, Codex r2 #1; no se revive la copia) o ya no tiene la cuenta que enseñaba.
 */
internal fun mesaDeLaVentana(copia: DiningTable, plano: TablesUiState, abriendo: Boolean = false): DiningTable? {
    val vigente = plano.tables.firstOrNull { it.id == copia.id }
    return when {
        // hz:9a3fa1e1:D4 (N86, 23-dic): la cuenta propia ya salió en el plano y su respuesta no llega: «Barra 6» decía «Barra 7» en «Abriendo…».
        abriendo -> copia
        // hz:518a5782:D7 (Codex r1 #1): una lista vacía YA LEÍDA (el DUEÑO quitó la última mesa) también cierra; sólo mientras carga
        // se conserva la copia.
        plano.tables.isEmpty() && plano.isLoading -> copia
        // hz:9a3fa1e1:D4: «Abrir cuenta» no es de un lugar en particular: si otro aparato lo ocupó, la ventana sigue con el siguiente
        // libre. Antes se volvía la cuenta de ese otro cliente, con «Agregar productos».
        copia.isTabSlot && copia.isAvailable && vigente?.isAvailable != true -> plano.tables.lugarLibre()
        // hz:9a3fa1e1:D4 (N86, 23-dic): otro aparato la cobró con la ventana abierta, y «¿Cuántas personas?» quedaba justo donde estaba
        // «Cobrar»: el toque que ya iba abría la mesa otra vez.
        copia.hasOpenCheck && vigente?.isAvailable == true -> null
        else -> vigente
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
internal fun TablesScreenContent(
    modifier: Modifier = Modifier,
    uiState: TablesUiState,
    viewMode: TableViewMode,
    onNavigateBack: () -> Unit,
    onViewModeChange: (TableViewMode) -> Unit,
    onAreaFilterChange: (String?) -> Unit,
    onRetry: () -> Unit,
    onTableClick: (DiningTable) -> Unit,
    onQuarantineClick: () -> Unit = {},
    esperaDe: (DiningTable) -> EsperaDeMesa? = { null },
    avisaDelPlano: Boolean = true,
    avisos: SnackbarHostState = remember { SnackbarHostState() },
) {
    val areas = remember(uiState.tables) { uiState.areas }
    val area = uiState.areaALaVista(viewMode)
    Scaffold(
        modifier = modifier.sinDobleToque(),
        topBar = {
            Column {
                AvoqadoTopBar(
                    title = "Mesas",
                    // Sin conexión lo que se ve es de antes: se dice aquí, sin otra franja.
                    subtitle = when {
                        uiState.isLoading && uiState.tables.isNotEmpty() -> "Actualizando…"
                        uiState.isOffline && !avisaDelPlano -> "Último plano guardado"
                        else -> tablesSubtitle(uiState.tables)
                    },
                    onNavigationClick = onNavigateBack,
                    actions = {
                        // Oculto con count=0 (QuarantineBadgeButton se auto-esconde) — nunca
                        // compite por espacio en NEXGO 480×480 cuando no hay nada que revisar.
                        QuarantineBadgeButton(count = uiState.quarantineCount, onClick = onQuarantineClick)
                        TableViewModeToggle(mode = viewMode, onChange = onViewModeChange)
                    },
                )
                if (avisaDelPlano && (uiState.isOffline || uiState.planAlDia)) {
                    AvisoDelPlano(alDia = !uiState.isOffline, onRetry = onRetry)
                }
                if (areas.size > 1) {
                    val todas = if (viewMode == TableViewMode.LIST) listOf(null to "Todas") else emptyList()
                    FilaDeOpciones(todas + areas.map { it.id to it.name }, elegida = area, onElegir = onAreaFilterChange)
                }
            }
        },
        snackbarHost = { SnackbarHost(avisos) },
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
                Box(Modifier.fillMaxSize().padding(padding).padding(Spacing.Space6), contentAlignment = Alignment.Center) {
                    AvisoConReintento(uiState.errorMessage, "Reintentar", onRetry, conNube = true)
                }
            }

            uiState.tables.isEmpty() -> {
                TablesEmptyState(modifier = Modifier.padding(padding))
            }

            else -> {
                // Pull-to-refresh: el mesero también puede pedir un refresco a
                // mano (además del debounce por socket) — mismo componente que
                // Reportes/Pagos/Turnos (AvoqadoPullToRefresh.kt), mismo lenguaje.
                AvoqadoPullToRefresh(
                    isRefreshing = uiState.isRefreshing,
                    onRefresh = onRetry,
                    modifier = Modifier.padding(padding),
                ) {
                    // Cada área empieza desde arriba.
                    key(area) {
                        // Las cuentas sin mesa no tienen un lugar en el plano: también ahí salen en lista.
                        if (viewMode == TableViewMode.CANVAS && area != SIN_MESA) {
                            PlanoDeMesas(
                                mesas = remember(uiState.tables) { uiState.tables.filter { it.llaveDeArea == area } },
                                // Uno sin área es del plano de antes de que hubiera áreas: va en la primera.
                                elementos = remember(uiState.floorElements, areas) {
                                    uiState.floorElements.filter { (it.areaId ?: areas.first().id) == area }
                                },
                                activeSessionTableId = uiState.activeSessionTableId,
                                esperaDe = esperaDe,
                                onTableClick = onTableClick,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            ListaDeMesas(
                                mesas = uiState.tables,
                                areas = areas,
                                area = area,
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
    }
}

/** Cuántas mesas hay de cada una. Un lugar de barra no es una mesa: contarlo decía «36 libres» con 6. */
internal fun tablesSubtitle(tables: List<DiningTable>): String? {
    val counts = tables.filterNot { it.isTabSlot }.groupingBy { it.displayStatus() }.eachCount()
    val parts = buildList {
        counts[TableDisplayStatus.FREE]?.let { add("$it libre${if (it == 1) "" else "s"}") }
        counts[TableDisplayStatus.OCCUPIED]?.let { add("$it ocupada${if (it == 1) "" else "s"}") }
        counts[TableDisplayStatus.RESERVED]?.let { add("$it reservada${if (it == 1) "" else "s"}") }
        counts[TableDisplayStatus.NEEDS_ATTENTION]?.let { add("$it en atención") }
    }
    return parts.joinToString(" · ").ifBlank { null }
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
            .selectableGroup(),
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
            .size(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(20.dp))
    }
}

// ══════════════════════════════════════════════════════════════════════
// AVISO DEL PLANO GUARDADO — mismos colores que la franja de arriba (DeviceAlertBanner)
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
            .background(if (alDia) FranjaVerde else FranjaNaranja)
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
// LISTA — por área: primero las que tienen gente; las libres, juntas
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun ListaDeMesas(
    mesas: List<DiningTable>,
    areas: List<AreaSummary>,
    /** `null` = todas, cada una con su título. */
    area: String?,
    activeSessionTableId: String?,
    esperaDe: (DiningTable) -> EsperaDeMesa?,
    onTableClick: (DiningTable) -> Unit,
    modifier: Modifier = Modifier,
) {
    val porArea = remember(mesas) { mesas.sortedWith(ORDEN_DE_LA_LISTA).groupBy { it.llaveDeArea } }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = Spacing.Space3, vertical = Spacing.Space2),
        verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
    ) {
        areas.filter { area == null || it.id == area }.forEach { grupo ->
            val (libres, conGente) = porArea[grupo.id].orEmpty().partition { it.displayStatus() == TableDisplayStatus.FREE }
            if (area == null) item(key = "area-${grupo.id}") { TituloDeGrupo(grupo.name) }
            // Los lugares de barra libres no son mesas que se escojan: «Abrir cuenta» toma el primero, como en el POS.
            val sinMesa = grupo.id == SIN_MESA
            if (sinMesa) {
                item(key = "abrir-cuenta") {
                    AvoqadoSecondaryButton(
                        text = "Abrir cuenta",
                        onClick = { onTableClick(libres.first()) },
                        enabled = libres.isNotEmpty(),
                        icon = Icons.Default.Add,
                    )
                }
            }
            items(conGente, key = { it.id }) { table ->
                TableListRow(
                    table = table,
                    isMySession = table.id == activeSessionTableId,
                    espera = esperaDe(table),
                    onClick = { onTableClick(table) },
                )
            }
            if (!sinMesa) {
                items(libres.chunked(FICHAS_POR_RENGLON), key = { "libres-${it.first().id}" }) {
                    RenglonDeFichas(it, 56.dp, activeSessionTableId, esperaDe, onTableClick)
                }
            } else if (area != null && conGente.isEmpty()) {
                item(key = "sin-cuentas") {
                    Text(
                        text = "No hay cuentas sin mesa",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.Space4),
                    )
                }
            }
        }
    }
}

/** Las que tienen cuenta primero y cada grupo en el orden en que se cuentan (M2 antes que M10); las cuentas sin mesa, de la más vieja a la más nueva. */
private val ORDEN_DE_LA_LISTA: Comparator<DiningTable> =
    compareBy<DiningTable> { it.displayStatus() != TableDisplayStatus.OCCUPIED }
        .thenBy { it.primaryCheck?.createdAt?.takeIf { _ -> it.isTabSlot }.orEmpty() }
        .thenBy(ordenDeMesas) { it.number }

@Composable
private fun TableListRow(table: DiningTable, isMySession: Boolean, espera: EsperaDeMesa?, onClick: () -> Unit) {
    val status = table.displayStatus()
    val colores = coloresDeMesa(status, espera?.nivel)
    // Con varias cuentas (D85), la fila dice cuántas y suma lo que debe la mesa entera.
    val cuentas = table.openChecks
    val cuenta = cuentas.singleOrNull()
    val nombre = table.nombre()

    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colores.relleno, contentColor = colores.letra),
        border = BorderStroke(1.dp, colores.borde),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = Spacing.Space2)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = nombre,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // Una cuenta sin mesa se llama por su nombre («Juan»): en chico, cuál lugar de barra es.
                    listOfNotNull(etiquetaDeMesa(table.number).takeIf { it != nombre }, "Tu mesa".takeIf { isMySession }).forEach {
                        Text(" · $it", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, softWrap = false)
                    }
                }
                QuienYCuanto(
                    quien = cuenta?.waiterName,
                    cuanto = listOfNotNull(
                        "${cuentas.size} cuentas".takeIf { cuentas.size > 1 },
                        cuenta?.covers?.takeIf { it > 0 }?.let(::personas),
                        espera?.texto,
                        status.label().takeIf { cuentas.isEmpty() && !table.enTraslado },
                    ),
                    color = colores.letraChica,
                )
                // hz:ad478f92:D3: una cuenta salió de aquí sin confirmar, también si queda otra.
                table.avisoDeTraslado()?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colores.letraChica) }
            }
            if (cuentas.isNotEmpty()) Importe(table.openChecksTotalDisplay, restante = table.diceRestante, colorDelRotulo = colores.letraChica)
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// SIN MESAS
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

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

private val previewTables = listOf(
    DiningTable(
        id = "4",
        number = "M4",
        positionX = 0.7f,
        positionY = 0.25f,
        shape = "ROUND",
        areaName = "Terraza",
        areaId = "a1",
        openOrders = listOf(OpenCheckSummary(id = "o4", covers = 4, total = "12540.00".toBigDecimal(), waiterName = "María Fernanda González")),
    ),
    DiningTable(id = "1", number = "M1", capacity = 2, positionX = 0.2f, positionY = 0.25f, areaName = "Terraza", areaId = "a1"),
    DiningTable(id = "3", number = "M3", capacity = 6, positionX = 0.8f, positionY = 0.6f, status = "RESERVED", areaName = "Salón", areaId = "a2"),
    DiningTable(id = "2", number = "M2", capacity = 2, positionX = 0.35f, positionY = 0.65f, status = "CLEANING", areaName = "Salón", areaId = "a2"),
    DiningTable(id = "b1", number = "Barra 1", isTabSlot = true, openOrders = listOf(OpenCheckSummary(id = "ob", name = "Juan", waiterName = "Luis"))),
    DiningTable(id = "b2", number = "Barra 2", isTabSlot = true),
)

@Composable
private fun MesasDeMuestra(viewMode: TableViewMode, uiState: TablesUiState) {
    AvoqadoTheme {
        TablesScreenContent(
            uiState = uiState,
            viewMode = viewMode,
            onNavigateBack = {},
            onViewModeChange = {},
            onAreaFilterChange = {},
            onRetry = {},
            onTableClick = {},
            esperaDe = { if (it.hasOpenCheck) EsperaDeMesa(161, NivelDeEspera.ROJO) else null },
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Plano")
@Composable
private fun MesasEnPlanoPreview() = MesasDeMuestra(TableViewMode.CANVAS, TablesUiState(isLoading = false, tables = previewTables))

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Lista")
@Composable
private fun MesasEnListaPreview() = MesasDeMuestra(TableViewMode.LIST, TablesUiState(isLoading = false, tables = previewTables))

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Lista sin red")
@Composable
private fun MesasSinRedPreview() = MesasDeMuestra(TableViewMode.LIST, TablesUiState(isLoading = false, tables = previewTables, isOffline = true))

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "«Mesas actualizadas» (D8)")
@Composable
private fun MesasAlDiaPreview() = MesasDeMuestra(TableViewMode.LIST, TablesUiState(isLoading = false, tables = previewTables, planAlDia = true))
