package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.variantes.AccionAlElegir
import com.jaac.avoqado_tpv.core.domain.variantes.DatosDeFamilia
import com.jaac.avoqado_tpv.core.domain.variantes.EntradaDeCatalogo
import com.jaac.avoqado_tpv.core.domain.variantes.Familia
import com.jaac.avoqado_tpv.core.domain.variantes.OpcionDeVariante
import com.jaac.avoqado_tpv.core.domain.variantes.TextosVariantes
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoFullScreenLoading
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoSecondaryButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.components.LineaDeRebaja
import com.jaac.avoqado_tpv.core.presentation.components.variantes.HojaDeVariantes
import com.jaac.avoqado_tpv.core.presentation.components.variantes.textoDePrecio
import com.jaac.avoqado_tpv.core.presentation.systemui.TecladoSinEmpujarEffect
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.domain.ExtraElegido
import com.jaac.avoqado_tpv.features.tables.domain.alCarrito
import com.jaac.avoqado_tpv.features.tables.domain.alternarExtra
import com.jaac.avoqado_tpv.features.tables.domain.conElMenuDeAhora
import com.jaac.avoqado_tpv.features.tables.domain.dejaRepetir
import com.jaac.avoqado_tpv.features.tables.domain.faltaElegir
import com.jaac.avoqado_tpv.features.tables.domain.minimoExigido
import com.jaac.avoqado_tpv.features.tables.domain.minimoInalcanzable
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuCategory
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import com.jaac.avoqado_tpv.features.tables.domain.puedeSumar
import com.jaac.avoqado_tpv.features.tables.domain.restarExtra
import com.jaac.avoqado_tpv.features.tables.domain.sumarExtra
import com.jaac.avoqado_tpv.features.tables.domain.textoDelBoton
import com.jaac.avoqado_tpv.features.tables.domain.vecesElegida
import kotlinx.coroutines.launch
import java.math.BigDecimal

/**
 * «Agregar productos»: el menú para armar la ronda. Se abre encima de «Ver cuenta»; de aquí se regresa a revisarla o se envía de una vez
 * ([onEnviarRonda]: vuelve a la cuenta y la manda por el mismo camino de siempre).
 *
 * Producto SIN extras → un toque lo agrega (y suma si ya estaba). CON extras → abre [HojaDeExtras]; «Agregar» espera a que cada grupo
 * obligatorio tenga lo suyo, y en un grupo con «repetir» cada opción lleva − n + (`domain/SeleccionDeExtrasDeMesas.kt`, hz:5fad4f26:D12).
 *
 * Una FAMILIA de variantes (talla/color) sale como UN solo botón («3 variantes», «desde $199.00»): tocarlo abre la hoja de tallas
 * y la variante elegida sigue el camino de arriba (con extras ⇒ su hoja; si no ⇒ se agrega).
 */
@Composable
fun TableMenuScreen(
    onNavigateBack: () -> Unit,
    onEnviarRonda: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TableMenuViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingLines by viewModel.pendingCart.lines.collectAsStateWithLifecycle()
    val enCamino by viewModel.pendingCart.enCamino.collectAsStateWithLifecycle()
    val mesa by viewModel.tableSession.active.collectAsStateWithLifecycle()
    var productoConExtras by remember { mutableStateOf<MenuProduct?>(null) }
    // `groupId` de la familia cuya hoja de tallas está abierta (null = cerrada).
    var familiaAbierta by remember { mutableStateOf<String?>(null) }
    // null = el buscador está cerrado.
    var busqueda by rememberSaveable { mutableStateOf<String?>(null) }

    // Se recuerda para no reagrupar en cada recomposición (la PAX tiene poca RAM); sólo cambia con el catálogo, la categoría o la búsqueda.
    val entradas = remember(uiState.products, uiState.categories, uiState.selectedCategoryId, uiState.familias, busqueda) {
        uiState.entradas(busqueda.orEmpty())
    }

    BackHandler(enabled = busqueda != null) { busqueda = null }
    TecladoSinEmpujarEffect()

    Box(modifier = modifier.sinDobleToque(Triple(familiaAbierta, busqueda == null, uiState.products.isEmpty()))) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                AvoqadoTopBar(
                    title = "Agregar productos",
                    subtitle = mesa?.label,
                    onNavigationClick = onNavigateBack,
                    actions = {
                        if (busqueda == null && uiState.products.isNotEmpty()) {
                            IconButton(onClick = { busqueda = "" }) { Icon(Icons.Default.Search, contentDescription = "Buscar") }
                        }
                    },
                )
            },
            bottomBar = {
                PieDelMenu(
                    total = pendingLines.fold(BigDecimal.ZERO) { suma, line -> suma + line.lineTotal }.takeIf { pendingLines.isNotEmpty() },
                    enviando = enCamino.isNotEmpty(),
                    aviso = uiState.avisoCatalogo,
                    onVerCuenta = onNavigateBack,
                    onEnviar = onEnviarRonda,
                )
            },
            containerColor = MaterialTheme.colorScheme.background,
        ) { padding ->
            when {
                uiState.isLoading && uiState.products.isEmpty() -> {
                    AvoqadoFullScreenLoading(message = "Cargando menú…", modifier = Modifier.padding(padding))
                }

                uiState.errorMessage != null && uiState.products.isEmpty() -> {
                    Box(modifier = Modifier.padding(padding).fillMaxSize().padding(horizontal = Spacing.Space6), contentAlignment = Alignment.Center) {
                        AvisoConReintento(uiState.errorMessage!!, "Reintentar", viewModel::load, conNube = true)
                    }
                }

                else -> {
                    // Con el teclado abierto se acorta la lista y el pie queda debajo: así caben resultados.
                    Column(modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding()) {
                        val buscando = busqueda
                        if (buscando != null) {
                            BuscadorDelMenu(texto = buscando, onTexto = { busqueda = it }, onCerrar = { busqueda = null })
                        } else if (uiState.categories.size > 1) {
                            CategoriasDelMenu(uiState.categories, uiState.selectedCategoryId, viewModel::selectCategory)
                        }
                        ProductGrid(
                            entradas = entradas,
                            cartQuantities = pendingLines.groupingBy { it.productId }.fold(0) { suma, line -> suma + line.quantity },
                            vacio = if (buscando.isNullOrBlank()) "No hay productos en esta categoría." else "Sin resultados para “$buscando”",
                            onProductTap = { product -> if (product.hasModifiers) productoConExtras = product else viewModel.addSimple(product) },
                            onFamilyTap = { familia -> familiaAbierta = familia.groupId },
                            // Otra categoría u otra búsqueda empieza arriba, no a media lista.
                            state = remember(uiState.selectedCategoryId, busqueda) { LazyGridState() },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        // 🧩 Hoja de tallas de la familia tocada. Va DESPUÉS del Scaffold para pintarse encima de él, y cubre toda la pantalla consumiendo
        // los toques. El Box acota el zIndex(100f) de la hoja. La hoja de extras de abajo es una ventana propia (ModalBottomSheet): queda
        // encima de todo, y ésta ya está cerrada cuando se abre (se cierra PRIMERO al elegir).
        val familiaDeLaHoja = familiaAbierta?.let { uiState.familias[it] }
        if (familiaAbierta != null && familiaDeLaHoja == null) {
            // La familia ya no existe (catálogo refrescado sin ella): la hoja se cierra sola.
            LaunchedEffect(familiaAbierta) { familiaAbierta = null }
        }
        if (familiaDeLaHoja != null) {
            Box(modifier = Modifier.fillMaxSize()) {
                HojaDeVariantes(
                    familia = familiaDeLaHoja,
                    reglas = reglasDeMesas,
                    precioTexto = { pesos(it.price) },
                    // Mesas no conoce existencias: no hay aviso de «Agotado» que dar (ni el «se puede vender igual» de Android).
                    aviso = { null },
                    onCerrar = { familiaAbierta = null },
                    onElegir = { elegida ->
                        // 1º cerrar la hoja (la entrega es única por apertura); 2º resolver la variante por id en el catálogo de AHORA;
                        // 3º el camino de hoy: con extras ⇒ la hoja de ESA variante; si no ⇒ agregarla a la ronda.
                        familiaAbierta = null
                        when (val accion = accionAlElegirEnMesas(viewModel.productoVigente(elegida.id))) {
                            is AccionAlElegir.Agregar -> viewModel.addSimple(accion.variante)
                            is AccionAlElegir.AbrirExtras -> productoConExtras = accion.variante
                            is AccionAlElegir.NoDisponible, AccionAlElegir.Cerrar -> viewModel.avisarQueYaNoEsta(elegida.name)
                        }
                    },
                )
            }
        }
    }

    productoConExtras?.let { tocado ->
        // Se decide al ABRIR la hoja: entra el que enseñó, aunque llegue otro menú o pase su hora antes de «Agregar». Otra vez sólo si la
        // cuenta cambia de cliente con ella abierta (hz:2eb4740a:D14).
        val grupo by viewModel.pendingCart.grupo.collectAsStateWithLifecycle()
        val (delGrupo, automatico) = remember(tocado.id, grupo) { grupo to viewModel.automaticoDe(tocado, grupo) }
        // El menú del SERVIDOR puede llegar con la hoja abierta: se sigue con el producto de AHORA y, si ya no está, se cierra y se dice.
        val product = uiState.products.firstOrNull { it.id == tocado.id }
        if (product == null) {
            LaunchedEffect(tocado.id) {
                viewModel.avisarQueYaNoEsta(tocado.name)
                productoConExtras = null
            }
        } else {
            HojaDeExtras(
                product = product,
                onDismiss = { productoConExtras = null },
                onConfirm = { quantity, selected ->
                    viewModel.addWithModifiers(product, quantity, selected, automatico, delGrupo)
                    productoConExtras = null
                },
                automatico = automatico,
            )
        }
    }
}

/** hz:9a3fa1e1:D4: «Enviar ronda» también desde el menú, en el mismo lugar que en «Ver cuenta»; antes había que regresar para enviarla. */
@Composable
private fun PieDelMenu(
    /** Lo capturado sin enviar; `null` = nada. */
    total: BigDecimal?,
    /** La ronda anterior sigue en camino: ésta espera a que termine. */
    enviando: Boolean,
    /** D86: sin red se pide del menú guardado en la terminal; se dice aquí abajo para que los productos no se muevan bajo el dedo. */
    aviso: String?,
    onVerCuenta: () -> Unit,
    onEnviar: () -> Unit,
) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        aviso?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.Space4, end = Spacing.Space4, top = Spacing.Space3),
            )
        }
        Row(
            modifier = Modifier.padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvoqadoSecondaryButton(text = "Ver cuenta", onClick = onVerCuenta, modifier = if (total == null) Modifier.weight(1f) else Modifier)
            total?.let {
                AvoqadoButton(text = "Enviar ronda · ${pesos(it)}", onClick = onEnviar, loading = enviando, modifier = Modifier.weight(1f).sinToquesDeAntes(!enviando))
            }
        }
    }
}

@Composable
private fun BuscadorDelMenu(texto: String, onTexto: (String) -> Unit, onCerrar: () -> Unit) {
    val foco = remember { FocusRequester() }
    val teclado = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { foco.requestFocus() }
    OutlinedTextField(
        value = texto,
        onValueChange = onTexto,
        placeholder = { Text("Buscar en todo el menú") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            IconButton(onClick = { if (texto.isEmpty()) onCerrar() else onTexto("") }) {
                Icon(Icons.Default.Close, contentDescription = if (texto.isEmpty()) "Cerrar la búsqueda" else "Borrar lo escrito")
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { teclado?.hide() }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space3, vertical = Spacing.Space2).focusRequester(foco),
    )
}

@Composable
private fun CategoriasDelMenu(categories: List<MenuCategory>, selectedCategoryId: String?, onSelect: (String?) -> Unit) {
    FilaDeOpciones(listOf(null to "Todos") + categories.map { it.id to it.name }, selectedCategoryId, onSelect)
}

@Composable
internal fun ProductGrid(
    entradas: List<EntradaDeCatalogo<MenuProduct>>,
    cartQuantities: Map<String, Int>,
    vacio: String,
    onProductTap: (MenuProduct) -> Unit,
    onFamilyTap: (Familia<MenuProduct>) -> Unit,
    state: LazyGridState,
    modifier: Modifier = Modifier,
) {
    if (entradas.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(
                text = vacio,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(Spacing.Space6),
            )
        }
        return
    }

    // Todos los botones miden lo mismo: si en la lista hay alguna familia, los demás apartan el renglón de «3 variantes».
    val sinVariantes = "".takeIf { entradas.any { it is EntradaDeCatalogo.DeFamilia } }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = state,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = Spacing.Space3, vertical = Spacing.Space2),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Space2),
        verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
    ) {
        items(entradas, key = { claveDeEntradaDeMesas(it) }) { entrada ->
            when (entrada) {
                is EntradaDeCatalogo.Suelto -> {
                    val product = entrada.producto
                    ProductTile(
                        name = product.name,
                        priceText = product.priceDisplay,
                        cartQuantity = cartQuantities[product.id] ?: 0,
                        variantes = sinVariantes,
                        onClick = { onProductTap(product) },
                    )
                }
                // El botón de una familia NO agrega nada: abre la hoja de tallas.
                is EntradaDeCatalogo.DeFamilia -> {
                    val familia = entrada.familia
                    val precio = reglasDeMesas.textoDePrecio(familia, ::pesos)
                    ProductTile(
                        name = familia.nombre,
                        priceText = precio,
                        cartQuantity = cantidadEnLaRondaDeFamilia(familia, cartQuantities),
                        variantes = TextosVariantes.variantes(familia.variantes.size),
                        onClick = { onFamilyTap(familia) },
                        // «Playera, 3 variantes, desde $199.00»: igual que el botón de familia de Cobrar.
                        modifier = Modifier.semantics {
                            contentDescription = TextosVariantes.accesibleFamilia(familia.nombre, familia.variantes.size, precio)
                        },
                    )
                }
            }
        }
    }
}

/** El botón de un producto, o de una familia si trae [variantes] («3 variantes»): entonces [priceText] es el «desde …». */
@Composable
internal fun ProductTile(
    name: String,
    priceText: String,
    /** Cuántos van en la ronda, con extras o sin ellos. */
    cartQuantity: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variantes: String? = null,
) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space3, vertical = Spacing.Space2)) {
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // El número va junto al precio: arriba tapaba el nombre y, al aparecer, lo partía distinto.
            Row(verticalAlignment = Alignment.Bottom) {
                Column(modifier = Modifier.weight(1f)) {
                    variantes?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                    Text(
                        text = priceText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (cartQuantity > 0) {
                    Box(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.primary, CircleShape)
                            // Lo que mide el renglón del precio: el botón no crece al agregar el primero.
                            .defaultMinSize(minWidth = 24.dp, minHeight = 20.dp)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$cartQuantity",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// EXTRAS — hoja propia de Mesas (no reusa nada de checkout/ordering)
// ══════════════════════════════════════════════════════════════════════

/** La misma cuenta que hará la ronda. */
private fun renglonPorAgregar(product: MenuProduct, cantidad: Int, elegidos: List<ExtraElegido>, automatico: AutomaticoDelRenglon?) =
    PendingRoundCart.Line(
        productId = product.id,
        name = product.name,
        unitPrice = product.price,
        quantity = cantidad,
        modifiers = alCarrito(product.modifierGroups, elegidos),
        automatico = automatico,
    )

/** «Agregar · $59.00», «Agregar 2 · $118.00» o lo que falta («Selecciona Salsas»). */
internal fun textoParaAgregar(product: MenuProduct, cantidad: Int, elegidos: List<ExtraElegido>, automatico: AutomaticoDelRenglon? = null): String {
    if (product.modifierGroups.any { faltaElegir(it, elegidos) }) return textoDelBoton(product.modifierGroups, elegidos)
    return "Agregar${if (cantidad > 1) " $cantidad" else ""} · ${pesos(renglonPorAgregar(product, cantidad, elegidos, automatico).lineTotal)}"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HojaDeExtras(
    product: MenuProduct,
    onDismiss: () -> Unit,
    onConfirm: (quantity: Int, selected: List<PendingRoundCart.Modifier>) -> Unit,
    /** El que se le puso solo al abrir la hoja: el mismo que entra al tocar «Agregar». */
    automatico: AutomaticoDelRenglon? = null,
) {
    var cantidad by rememberSaveable(product.id) { mutableIntStateOf(1) }
    // hz:5fad4f26:D12: una entrada por VEZ que se elige (la misma regla que «Cobrar» y ANDROID): «Verde ×2» son dos entradas.
    var tocados by remember(product.id) { mutableStateOf(emptyList<ExtraElegido>()) }
    val elegidos = conElMenuDeAhora(product.modifierGroups, tocados)
    val pendiente = product.modifierGroups.firstOrNull { faltaElegir(it, elegidos) }
    val alPendiente = remember { BringIntoViewRequester() }
    val alcance = rememberCoroutineScope()

    // El nombre y el botón quedan fijos (en la PAX, un producto con varios grupos dejaba «Agregar» fuera de la pantalla): sólo se deslizan los extras.
    HojaDeMesas(
        titulo = product.name,
        explicacion = product.priceDisplay,
        onDismiss = onDismiss,
        boton = {
            val texto = textoParaAgregar(product, cantidad, elegidos, automatico)
            val rebaja = renglonPorAgregar(product, cantidad, elegidos, automatico).rebajaDelAutomatico
            if (automatico != null && rebaja > 0) LineaDeRebaja(automatico.etiqueta, rebaja, Modifier.padding(bottom = Spacing.Space2))
            if (pendiente == null || minimoInalcanzable(pendiente)) {
                AvoqadoButton(
                    text = texto,
                    onClick = { onConfirm(cantidad, alCarrito(product.modifierGroups, elegidos)) },
                    enabled = pendiente == null,
                    fullWidth = true,
                )
            } else {
                // Lo obligatorio puede estar abajo, fuera de la vista: el botón que lo pide lleva ahí.
                AvoqadoSecondaryButton(text = texto, onClick = { alcance.launch { alPendiente.bringIntoView() } }, fullWidth = true)
            }
        },
    ) {
        val estado = rememberScrollState()
        Column(Modifier.weight(1f, fill = false).desvanecidaSiSigue(estado).verticalScroll(estado)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Cantidad", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                MasMenos(cantidad, onCantidad = { cantidad = it }, menos = "Uno menos", mas = "Uno más", puedeMenos = cantidad > 1)
            }
            product.modifierGroups.forEach { group ->
                Column(if (group === pendiente) Modifier.bringIntoViewRequester(alPendiente) else Modifier) {
                    GrupoDeExtras(group, elegidos, onCambio = { tocados = it })
                }
            }
        }
    }
}

@Composable
private fun GrupoDeExtras(group: MenuModifierGroup, elegidos: List<ExtraElegido>, onCambio: (List<ExtraElegido>) -> Unit) {
    HorizontalDivider(Modifier.padding(vertical = Spacing.Space3))
    Text(
        text = group.name + if (group.required) " · Obligatorio" else "",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
    )
    indicacionDelGrupo(group)?.let { indicacion ->
        Text(text = indicacion, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (faltaElegir(group, elegidos) && minimoInalcanzable(group)) {
        // Menú guardado por una versión anterior (sin «repetir»): pide más de lo que esta hoja deja elegir.
        Text(
            text = "El menú de esta terminal no deja completar ${group.name}. Con internet, sal y vuelve a «Agregar productos» para traer el menú nuevo.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    group.modifiers.forEach { mod -> RenglonDeExtra(group, mod, elegidos, onCambio) }
}

/** Responde en todo el renglón, no sólo en el círculo; en un grupo con «repetir» lleva − n +. */
@Composable
internal fun RenglonDeExtra(
    group: MenuModifierGroup,
    mod: MenuModifier,
    elegidos: List<ExtraElegido>,
    onCambio: (List<ExtraElegido>) -> Unit,
) {
    val veces = vecesElegida(elegidos, group, mod)
    // Ya se eligió el máximo: las demás casillas se apagan, en vez de no hacer nada al tocarlas.
    val sePuede = group.dejaRepetir || group.isSingleChoice || veces > 0 || puedeSumar(elegidos, group, mod)
    val alTocar = { onCambio(alternarExtra(elegidos, group, mod)) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    group.dejaRepetir -> Modifier
                    group.isSingleChoice -> Modifier.selectable(selected = veces > 0, role = Role.RadioButton, onClick = alTocar)
                    else -> Modifier.toggleable(value = veces > 0, enabled = sePuede, role = Role.Checkbox) { alTocar() }
                },
            )
            .heightIn(min = 48.dp)
            .alpha(if (sePuede) 1f else 0.5f),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            group.dejaRepetir -> Unit
            group.isSingleChoice -> RadioButton(selected = veces > 0, onClick = null)
            else -> Checkbox(checked = veces > 0, onCheckedChange = null)
        }
        Text(text = mod.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (mod.price.signum() != 0) {
            Text(
                text = if (mod.price.signum() > 0) "+${pesos(mod.price)}" else pesos(mod.price),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (group.dejaRepetir) {
            // La misma opción varias veces, hasta su tope y el máximo del grupo.
            MasMenos(
                cantidad = veces,
                onCantidad = { onCambio(if (it < veces) restarExtra(elegidos, group, mod) else sumarExtra(elegidos, group, mod)) },
                menos = "Una ${mod.name} menos",
                mas = "Una ${mod.name} más",
                puedeMenos = veces > 0,
                puedeMas = puedeSumar(elegidos, group, mod),
            )
        }
    }
}

/**
 * La indicación bajo el nombre del grupo (hz:5fad4f26:D12): cuántas pide y cuántas deja, en una línea. `null` si no hay nada que decir
 * (el radio de siempre, o un grupo sin mínimo ni máximo).
 */
internal fun indicacionDelGrupo(grupo: MenuModifierGroup): String? {
    val minimo = minimoExigido(grupo)
    val maximo = grupo.maxSelections
    val repite = if (grupo.dejaRepetir) " (puedes repetir)" else ""
    return when {
        grupo.isSingleChoice && !grupo.dejaRepetir -> null
        minimo > 0 && maximo != null && maximo == minimo -> "Elige $minimo$repite"
        minimo > 0 && maximo != null -> "Elige de $minimo a $maximo$repite"
        minimo > 1 -> "Elige al menos $minimo$repite"
        maximo != null -> "Hasta $maximo$repite"
        grupo.dejaRepetir -> "Puedes repetir"
        else -> null
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

private val previewCategories = listOf(
    MenuCategory(id = "c1", name = "Bebidas"),
    MenuCategory(id = "c2", name = "Comida"),
)

private val previewProducts = listOf(
    MenuProduct(id = "p1", name = "Café americano", price = BigDecimal("45.00"), categoryId = "c1"),
    MenuProduct(id = "p2", name = "Croissant de jamón y queso", price = BigDecimal("65.00"), categoryId = "c2"),
    MenuProduct(
        id = "p3",
        name = "Agua mineral",
        price = BigDecimal("30.00"),
        categoryId = "c1",
        modifierGroups = listOf(
            MenuModifierGroup(id = "g1", name = "Tamaño", type = "SINGLE_CHOICE", required = true, modifiers = listOf(
                MenuModifier(id = "m1", name = "Chica"),
                MenuModifier(id = "m2", name = "Grande", price = BigDecimal("15.00")),
            )),
        ),
    ),
)

// Tres familias entre los productos de siempre: playeras (precios distintos ⇒ «desde $199.00»), tazas (todas iguales ⇒ «$89.00») y una
// camisa de nombre largo y precio de cuatro cifras («desde $1299.00»).
private fun varianteDePreview(id: String, nombre: String, grupo: String, nombreGrupo: String, talla: String, indice: Int, precio: String) =
    MenuProduct(
        id = id,
        name = "$nombre $talla",
        price = BigDecimal(precio),
        familia = DatosDeFamilia(grupo, nombreGrupo, null, listOf(OpcionDeVariante("Talla", talla, 0, indice))),
    )

private val previewProductosConFamilias = listOf(
    previewProducts[0],
    varianteDePreview("v1", "Playera", "g-playera", "Playera deportiva", "S", 0, "199.00"),
    previewProducts[1],
    varianteDePreview("v2", "Playera", "g-playera", "Playera deportiva", "M", 1, "199.00"),
    varianteDePreview("v3", "Playera", "g-playera", "Playera deportiva", "L", 2, "249.00"),
    previewProducts[2],
    varianteDePreview("t1", "Taza", "g-taza", "Taza", "Chica", 0, "89.00"),
    varianteDePreview("t2", "Taza", "g-taza", "Taza", "Grande", 1, "89.00"),
    varianteDePreview("c1", "Camisa de lino con bordado", "g-camisa", "Camisa de lino con bordado", "M", 0, "1299.00"),
    varianteDePreview("c2", "Camisa de lino con bordado", "g-camisa", "Camisa de lino con bordado", "L", 1, "1899.00"),
)

@Composable
private fun MenuDeMuestra(entradas: List<EntradaDeCatalogo<MenuProduct>>, cantidades: Map<String, Int>) {
    AvoqadoTheme {
        Scaffold(
            topBar = {
                AvoqadoTopBar(title = "Agregar productos", onNavigationClick = {}, actions = { IconButton(onClick = {}) { Icon(Icons.Default.Search, null) } })
            },
            bottomBar = { PieDelMenu(total = BigDecimal("1250.00"), enviando = false, aviso = null, onVerCuenta = {}, onEnviar = {}) },
        ) { padding ->
            Column(Modifier.padding(padding)) {
                CategoriasDelMenu(categories = previewCategories, selectedCategoryId = null, onSelect = {})
                ProductGrid(
                    entradas = entradas,
                    cartQuantities = cantidades,
                    vacio = "",
                    onProductTap = {},
                    onFamilyTap = {},
                    state = remember { LazyGridState() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun TableMenuScreenPreview() = MenuDeMuestra(previewProducts.map { EntradaDeCatalogo.Suelto(it) }, mapOf("p1" to 2, "p2" to 12))

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — familias entre productos")
@Composable
private fun TableMenuFamiliasPreview() = MenuDeMuestra(
    reglasDeMesas.agruparCatalogo(previewProductosConFamilias, reglasDeMesas.familiasDe(previewProductosConFamilias)),
    // 2 playeras S ya en la ronda ⇒ el botón de la familia lleva «2», como un producto suelto.
    mapOf("p1" to 2, "v1" to 2),
)

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — extras")
@Composable
private fun HojaDeExtrasPreview() {
    AvoqadoTheme { HojaDeExtras(product = previewProducts[2], onDismiss = {}, onConfirm = { _, _ -> }) }
}
