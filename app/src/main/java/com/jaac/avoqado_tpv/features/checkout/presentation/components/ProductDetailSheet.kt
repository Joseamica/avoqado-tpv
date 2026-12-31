package com.jaac.avoqado_tpv.features.checkout.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.presentation.components.LineaDeRebaja
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.checkout.domain.alternarExtra
import com.jaac.avoqado_tpv.features.checkout.domain.dejaRepetir
import com.jaac.avoqado_tpv.features.checkout.domain.elegidasEnElGrupo
import com.jaac.avoqado_tpv.features.checkout.domain.faltaElegir
import com.jaac.avoqado_tpv.features.checkout.domain.minimoInalcanzable
import com.jaac.avoqado_tpv.features.checkout.domain.puedeSumar
import com.jaac.avoqado_tpv.features.checkout.domain.restarExtra
import com.jaac.avoqado_tpv.features.checkout.domain.sumarExtra
import com.jaac.avoqado_tpv.features.checkout.domain.textoDelBotonPendiente
import com.jaac.avoqado_tpv.features.checkout.domain.vecesElegida
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierGroup
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import java.math.BigDecimal

/**
 * Bottom-sheet content for choosing modifiers on a product (Image 13 pattern).
 *
 * - Top: price (big bold) + product name + category subtitle + close X
 * - For each [ModifierGroup]: title + "Requerido X/Y" badge (red when unmet),
 *   then a list of options. SINGLE_CHOICE uses radio buttons, MULTIPLE_CHOICE
 *   uses checkboxes. Max-selections enforced silently (extra taps are no-ops
 *   when the cap is hit on MULTIPLE_CHOICE; SINGLE_CHOICE always replaces).
 * - hz:5fad4f26:D9: a group with «repetir» (`dejaRepetir`) shows − n + on each
 *   option instead of a checkbox, like the ANDROID POS: the same option can be
 *   picked again up to its `maxQuantity` and the group's max. Rules live in
 *   `SeleccionDeExtras.kt`.
 * - Bottom: "Agregar al carrito $X.XX" — disabled until every required group
 *   has its `effectiveMinSelections` met (an optional group never blocks).
 *
 * The price ticks up as the operator selects priced modifiers so they see
 * the running total before committing.
 */
@Composable
fun ProductDetailSheet(
    product: Product,
    onClose: () -> Unit,
    onAddToCart: (List<SelectedModifier>) -> Unit,
    modifier: Modifier = Modifier,
    /** hz:2eb4740a:D13: el que se le puso solo al abrir la ficha: el mismo que entra al tocar «Agregar». */
    automatico: AutomaticoDelRenglon? = null,
) {
    // Una entrada por cada vez que se eligió una opción («Verde ×2» = dos entradas): así entra al carrito y así viaja al SERVIDOR.
    // La hoja nunca cambia de producto sola: si el catálogo lo cambia, `CheckoutScreen` la cierra y avisa (Codex r2 #1 y #2).
    var elegidos by remember(product.id) {
        mutableStateOf<List<SelectedModifier>>(emptyList())
    }

    val basePriceCents = product.price.multiply(BigDecimal(100)).toInt()
    val modifierTotalCents = elegidos.sumOf { it.priceInCents }
    val totalCents = basePriceCents + modifierTotalCents
    val formattedTotal = "$${String.format(java.util.Locale.US, "%,.2f", totalCents / 100.0)}"
    val rebajaCents = automatico?.rebajaCents(totalCents.toLong(), piezas = 1) ?: 0

    // Groups sorted by displayOrder — same order the UI renders them.
    val orderedGroups = remember(product.id) {
        product.modifierGroups.sortedBy { it.displayOrder }
    }

    // First group whose required-min hasn't been met. Powers both the
    // disabled-state button label and the auto-scroll behavior.
    val firstUnmetIndex = orderedGroups.indexOfFirst { group -> faltaElegir(group, elegidos) }
    val firstUnmet: ModifierGroup? = orderedGroups.getOrNull(firstUnmetIndex)
    val canAdd = firstUnmet == null

    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .padding(horizontal = 16.dp),
    ) {
        // Top: close + price/name/category header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = formattedTotal,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = product.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = product.categoryName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onClose) {
                Icon(imageVector = Icons.Filled.Close, contentDescription = "Cerrar")
            }
        }

        HorizontalDivider()

        // Scrollable groups list. LazyColumn lets us scroll-to-index when the
        // operator taps the "Selecciona X" hint button below.
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            itemsIndexed(items = orderedGroups, key = { _, g -> g.id }) { _, group ->
                ModifierGroupSection(
                    group = group,
                    elegidos = elegidos,
                    onToggle = { mod -> elegidos = alternarExtra(elegidos, group, mod) },
                    onSumar = { mod -> elegidos = sumarExtra(elegidos, group, mod) },
                    onRestar = { mod -> elegidos = restarExtra(elegidos, group, mod) },
                )
            }
        }

        if (automatico != null && rebajaCents > 0) LineaDeRebaja(automatico.etiqueta, rebajaCents, Modifier.padding(top = 12.dp))
        // Footer — smart button.
        // - When all required groups satisfied: filled "Agregar al carrito $X.XX"
        // - When not: outlined "Selecciona [groupName] ↓" that scrolls to it.
        //   Keeping the button always enabled lets the operator tap-to-jump
        //   instead of staring at a grayed-out button wondering what's wrong.
        Button(
            onClick = {
                if (canAdd) {
                    onAddToCart(elegidos)
                } else if (firstUnmetIndex >= 0) {
                    scrollScope.launch { listState.animateScrollToItem(firstUnmetIndex) }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .height(52.dp),
            shape = RoundedCornerShape(26.dp),
            colors = if (canAdd) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.onSurface,
                    contentColor = MaterialTheme.colorScheme.surface,
                )
            } else {
                // Visible-but-secondary state: keeps the button tappable and
                // signals "you have work left" via warm error tint.
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            },
        ) {
            if (canAdd) {
                Text(
                    text = "Agregar al carrito $${String.format(java.util.Locale.US, "%,.2f", (totalCents - rebajaCents) / 100.0)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = firstUnmet?.let(::textoDelBotonPendiente).orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Icon(
                        imageVector = Icons.Filled.ArrowDownward,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModifierGroupSection(
    group: ModifierGroup,
    elegidos: List<SelectedModifier>,
    onToggle: (ProductModifier) -> Unit,
    onSumar: (ProductModifier) -> Unit,
    onRestar: (ProductModifier) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = group.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (group.effectiveMinSelections > 0) {
                val have = elegidasEnElGrupo(elegidos, group)
                val need = group.effectiveMinSelections
                val unmet = have < need
                Text(
                    text = "Requerido $have/$need",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (unmet) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
        }

        // Codex r1 #5: con la copia guardada del catálogo (p. ej. de antes de «repetir») este grupo no se puede completar.
        if (minimoInalcanzable(group)) {
            Text(
                text = "Con el catálogo guardado en esta terminal no se puede completar «${group.name}». " +
                    "Cierra esta ventana, toca Refrescar productos con internet y vuelve a abrir el producto.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        group.modifiers
            .sortedBy { it.displayOrder }
            .forEach { mod ->
                if (group.dejaRepetir) {
                    FilaConContador(
                        modifier = mod,
                        veces = vecesElegida(elegidos, group, mod),
                        puedeSumar = puedeSumar(elegidos, group, mod),
                        onSumar = { onSumar(mod) },
                        onRestar = { onRestar(mod) },
                    )
                } else {
                    ModifierRow(
                        modifier = mod,
                        selected = vecesElegida(elegidos, group, mod) > 0,
                        type = group.type,
                        onClick = { onToggle(mod) },
                    )
                }
            }
    }
}

/**
 * Una opción de un grupo que deja repetir, como la del POS de ANDROID: nombre, precio y «− n +». Tocar la fila suma una vez; el «+»
 * se apaga al llegar al máximo del grupo o al de la opción, y el «−» quita una.
 */
@Composable
private fun FilaConContador(
    modifier: ProductModifier,
    veces: Int,
    puedeSumar: Boolean,
    onSumar: () -> Unit,
    onRestar: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = puedeSumar, onClick = onSumar)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = modifier.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (veces > 0) FontWeight.SemiBold else null,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        // signum y no `!= ZERO`: un extra gratis llega del SERVIDOR como 0.0 y con `!=` saldría «-$0.00».
        if (modifier.priceAdjustment.signum() != 0) {
            Text(
                text = modifier.formattedPrice,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        Row(
            modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onRestar, enabled = veces > 0) {
                Icon(Icons.Filled.Remove, contentDescription = "Uno menos de ${modifier.name}", modifier = Modifier.size(20.dp))
            }
            Text(
                text = veces.toString(),
                style = MaterialTheme.typography.titleSmall,
                color = if (veces > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(onClick = onSumar, enabled = puedeSumar) {
                Icon(Icons.Filled.Add, contentDescription = "Uno más de ${modifier.name}", modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun ModifierRow(
    modifier: ProductModifier,
    selected: Boolean,
    type: ModifierType,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (type) {
            ModifierType.SINGLE_CHOICE -> RadioButton(selected = selected, onClick = onClick)
            ModifierType.MULTIPLE_CHOICE -> Checkbox(checked = selected, onCheckedChange = { onClick() })
        }
        Spacer(modifier = Modifier.size(8.dp))
        Text(
            text = modifier.name,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        // Como ANDROID: un extra gratis no enseña precio. signum y no `!= ZERO`: del SERVIDOR llega 0.0 y salía «-$0.00».
        if (modifier.priceAdjustment.signum() != 0) {
            Text(
                text = modifier.formattedPrice,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Preview
// ─────────────────────────────────────────────────────────────────────────

// hz:5fad4f26:D9: «Salsas» obligatorio con una sola opción repetible y mínimo 2 (el caso que dejaba sin vender) + un grupo opcional
// con mínimo, que ya no bloquea.
@Preview(name = "Extras — repetir (Salsas mín. 2)", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun ProductDetailRepetirPreview() {
    AvoqadoTheme {
        ProductDetailSheet(
            product = Product(
                id = "p-2",
                name = "Tacos al pastor",
                sku = "t-001",
                price = BigDecimal("50.00"),
                categoryId = "c-1",
                categoryName = "Tacos",
                description = null,
                emoji = "",
                imageUrl = null,
                available = true,
                modifierGroups = listOf(
                    ModifierGroup(
                        id = "g1",
                        name = "Salsas",
                        type = ModifierType.MULTIPLE_CHOICE,
                        required = true,
                        minSelections = 2,
                        allowMultiple = true,
                        allowRepeat = true,
                        modifiers = listOf(
                            ProductModifier("m1", "Verde", BigDecimal("10.00"), ModifierType.MULTIPLE_CHOICE, maxQuantity = 3),
                        ),
                    ),
                    ModifierGroup(
                        id = "g2",
                        name = "Extras",
                        type = ModifierType.MULTIPLE_CHOICE,
                        minSelections = 2,
                        modifiers = listOf(
                            ProductModifier("m2", "Queso", BigDecimal("15.00"), ModifierType.MULTIPLE_CHOICE),
                            ProductModifier("m3", "Cebolla", BigDecimal.ZERO, ModifierType.MULTIPLE_CHOICE),
                        ),
                    ),
                ),
            ),
            onClose = {},
            onAddToCart = {},
        )
    }
}

@Preview(name = "Modifier sheet — hamburguesa", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun ProductDetailHamburguesaPreview() {
    AvoqadoTheme {
        ProductDetailSheet(
            product = Product(
                id = "p-1",
                name = "Hamburguesa Clásica",
                sku = "h-001",
                price = BigDecimal("144.50"),
                categoryId = "c-1",
                categoryName = "Hamburguesas",
                description = null,
                emoji = "",
                imageUrl = null,
                available = true,
                modifierGroups = listOf(
                    ModifierGroup(
                        id = "g1",
                        name = "requerido!",
                        type = ModifierType.MULTIPLE_CHOICE,
                        required = true,
                        minSelections = 2,
                        maxSelections = 2,
                        modifiers = listOf(
                            ProductModifier("m1", "test1", BigDecimal("1.00"), ModifierType.MULTIPLE_CHOICE),
                            ProductModifier("m2", "test2", BigDecimal("2.00"), ModifierType.MULTIPLE_CHOICE),
                            ProductModifier("m3", "test3", BigDecimal("3.00"), ModifierType.MULTIPLE_CHOICE),
                        ),
                    ),
                    ModifierGroup(
                        id = "g2",
                        name = "Aderezos",
                        type = ModifierType.MULTIPLE_CHOICE,
                        modifiers = listOf(
                            ProductModifier("m4", "BBQ", BigDecimal("12.50"), ModifierType.MULTIPLE_CHOICE),
                            ProductModifier("m5", "Chipotle Mayo", BigDecimal("15.00"), ModifierType.MULTIPLE_CHOICE),
                            ProductModifier("m6", "Mostaza", BigDecimal.ZERO, ModifierType.MULTIPLE_CHOICE),
                        ),
                    ),
                ),
            ),
            onClose = {},
            onAddToCart = {},
        )
    }
}
