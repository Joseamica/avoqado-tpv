package com.jaac.avoqado_tpv.features.tables.presentation

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.systemui.ImmersiveSystemUiEffect
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import kotlinx.coroutines.launch

/**
 * hz:9a3fa1e1:D4 (22-dic): el cascarón de las hojas de Mesas. Se abre a toda la altura que pida su contenido (a media altura escondía las
 * opciones de abajo) y el botón que confirma se queda fijo: lo que se desliza es la lista ([contenido] con `weight(1f, fill = false)`).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun HojaDeMesas(
    titulo: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    explicacion: String? = null,
    /** Junto al título: el tiempo de la mesa. Si no cabe, baja completo. */
    pastillas: (@Composable () -> Unit)? = null,
    /** Debajo del título: el área, la cuenta y el mesero. */
    detalle: String? = null,
    /** La acción va en camino: la hoja no se cierra. Si se escondía, su ventana transparente seguía tapando la pantalla sin decir nada. */
    ocupada: Boolean = false,
    /** Lo que llega o se quita con la hoja ya abierta: ver [sinDobleToque]. */
    loQueSeVe: Any? = null,
    boton: (@Composable () -> Unit)? = null,
    contenido: @Composable ColumnScope.() -> Unit,
) {
    val vaEnCamino by rememberUpdatedState(ocupada)
    val seAbrio = remember { SystemClock.uptimeMillis() }
    val estado = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        // Recién abierta tampoco: el segundo toque sobre la mesa caía en lo oscuro y la cerraba.
        confirmValueChange = remember {
            { valor: SheetValue -> valor != SheetValue.Hidden || (!vaEnCamino && SystemClock.uptimeMillis() - seAbrio >= RECIEN_ABIERTO_MS) }
        },
    )
    val alcance = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = estado, modifier = modifier) {
        // Con «atrás», Material la esconde sin preguntarle a `confirmValueChange`.
        BackHandler(enabled = ocupada) {}
        ImmersiveSystemUiEffect()
        // hz:d5513640:D2: al salir o guardarse el teclado la hoja sube o baja: el segundo toque sobre un campo caía en otra cosa.
        Column(Modifier.sinDobleToque(loQueSeVe to WindowInsets.isImeVisible).fillMaxWidth().imePadding().padding(horizontal = Spacing.Space4).padding(bottom = Spacing.Space4)) {
            Row(verticalAlignment = if (detalle == null) Alignment.CenterVertically else Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
                        Text(titulo, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        pastillas?.let {
                            Row(Modifier.align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) { it() }
                        }
                    }
                    detalle?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                FilledTonalIconButton(
                    // Baja y se cierra, como al deslizarla. Recién abierta se quita sin bajar: `confirmValueChange` no la dejaría.
                    onClick = {
                        if (SystemClock.uptimeMillis() - seAbrio < RECIEN_ABIERTO_MS) onDismiss()
                        else alcance.launch { estado.hide() }.invokeOnCompletion { if (!estado.isVisible) onDismiss() }
                    },
                    enabled = !ocupada,
                    modifier = Modifier.padding(start = Spacing.Space2).size(44.dp),
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar", modifier = Modifier.size(20.dp))
                }
            }
            explicacion?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.Space1),
                )
            }
            Spacer(Modifier.height(Spacing.Space3))
            contenido()
            boton?.let {
                Spacer(Modifier.height(Spacing.Space3))
                it()
            }
        }
    }
}

/** Una lista que se lee del SERVIDOR: esperando, no se pudo leer (con «Reintentar»), no hay nada, o la lista. */
@Composable
internal fun ColumnScope.ListaDeLaHoja(
    cargando: Boolean,
    /** No se pudo leer. Nunca se dice «no hay» cuando en realidad no se pudo preguntar. */
    fallo: String?,
    /** Se leyó y no hay nada. */
    vacio: String?,
    onRetry: () -> Unit,
    lista: @Composable ColumnScope.() -> Unit,
) {
    when {
        cargando -> Box(Modifier.fillMaxWidth().padding(vertical = Spacing.Space6), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(32.dp))
        }

        fallo != null -> AvisoConReintento(fallo, "Reintentar", onRetry, conNube = true)
        vacio != null -> AvisoConReintento(vacio, "Actualizar", onRetry)
        else -> lista()
    }
}

/** Lo que se desliza de una hoja, entre su explicación y su botón fijo. [estado] = para llevar la lista a un renglón. */
@Composable
internal fun ColumnScope.ListaQueSeDesliza(estado: LazyListState = rememberLazyListState(), contenido: LazyListScope.() -> Unit) {
    LazyColumn(
        state = estado,
        modifier = Modifier.weight(1f, fill = false).desvanecidaSiSigue(estado),
        verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
        content = contenido,
    )
}

/**
 * La orilla de abajo se desvanece mientras haya más: cortada justo entre dos renglones, la lista parecía completa (a la cortesía le faltaban
 * dos motivos y nada lo decía; N86, 22-dic).
 */
internal fun Modifier.desvanecidaSiSigue(estado: ScrollableState): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        if (estado.canScrollForward) {
            drawRect(
                brush = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - 40.dp.toPx(), endY = size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** Los motivos de un toque y «Otro», que abre su renglón para escribirlo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Motivos(
    titulo: String,
    motivos: List<String>,
    elegido: String?,
    onElegir: (String) -> Unit,
    otro: String,
    onOtro: (String) -> Unit,
    enabled: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
        Text(titulo, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = Spacing.Space2))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.Space2), verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
            (motivos + OTRO_MOTIVO).forEach { opcion ->
                OpcionDeTexto(opcion, elegida = elegido == opcion, onClick = { onElegir(opcion) }, enabled = enabled)
            }
        }
        if (elegido == OTRO_MOTIVO) {
            // Lo único que sigue es escribirlo: se abre ya con el teclado.
            val foco = remember { FocusRequester() }
            LaunchedEffect(Unit) { foco.requestFocus() }
            OutlinedTextField(
                value = otro,
                onValueChange = onOtro,
                label = { Text("¿Cuál?") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().focusRequester(foco),
            )
        }
    }
}

internal const val OTRO_MOTIVO = "Otro"

/** Un aviso centrado con su botón para volver a intentar ([onClick] `null` = reintentar no sirve); [cargando] = ya se está intentando. */
@Composable
internal fun AvisoConReintento(texto: String, boton: String, onClick: (() -> Unit)?, conNube: Boolean = false, cargando: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.Space4)) {
        if (conNube) {
            Icon(
                imageVector = Icons.Default.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Spacing.Space2).size(40.dp),
            )
        }
        Text(texto, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        onClick?.let {
            Spacer(Modifier.height(Spacing.Space2))
            // Los dos miden 48 dp: el aviso no brinca al cambiar uno por otro.
            if (cargando) {
                CircularProgressIndicator(modifier = Modifier.padding(14.dp).size(20.dp), strokeWidth = 2.dp)
            } else {
                TextButton(onClick = it) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(boton, modifier = Modifier.padding(start = Spacing.Space2))
                }
            }
        }
    }
}

/** Una opción de la que se elige UNA. Lo elegido se ve por el color y por la orilla más gruesa, también en el tema claro. */
@Composable
internal fun OpcionElegible(
    elegida: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contenido: @Composable () -> Unit,
) {
    Surface(
        selected = elegida,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { role = Role.RadioButton },
        shape = CardDefaults.shape,
        color = if (elegida) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (elegida) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            width = if (elegida) 2.dp else 1.dp,
            color = if (elegida) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
        content = contenido,
    )
}

/** [OpcionElegible] con un texto al centro: las categorías del menú, las formas de dividir, los motivos de una cortesía. */
@Composable
internal fun OpcionDeTexto(texto: String, elegida: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OpcionElegible(elegida, onClick, modifier.heightIn(min = 44.dp), enabled) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = Spacing.Space3, vertical = Spacing.Space1)) {
            Text(texto, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

/** Opciones de las que se elige UNA, en un renglón que se desliza: las áreas de Mesas y las categorías del menú. La elegida siempre queda a la vista. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FilaDeOpciones(opciones: List<Pair<String?, String>>, elegida: String?, onElegir: (String?) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = Spacing.Space2)) {
        opciones.forEachIndexed { i, (id, nombre) ->
            key(id) {
                val aLaVista = remember { BringIntoViewRequester() }
                // Con otras opciones (en la lista de Mesas se agrega «Todas») la elegida cambia de lugar.
                LaunchedEffect(id == elegida, opciones.size) { if (id == elegida) aLaVista.bringIntoView() }
                // El margen va dentro de lo que se trae a la vista: sin él, la elegida quedaba pegada a la orilla.
                val margen = Modifier.padding(
                    start = if (i == 0) Spacing.Space3 else Spacing.Space1,
                    end = if (i == opciones.lastIndex) Spacing.Space3 else Spacing.Space1,
                )
                OpcionDeTexto(nombre, id == elegida, { onElegir(id) }, Modifier.bringIntoViewRequester(aLaVista).then(margen))
            }
        }
    }
}

/** «− 2 +» de 44 dp, el mismo en toda Mesas. [menos] y [mas] son para el lector de pantalla. */
@Composable
internal fun MasMenos(
    cantidad: Int,
    onCantidad: (Int) -> Unit,
    menos: String,
    mas: String,
    puedeMenos: Boolean,
    puedeMas: Boolean = true,
) {
    val boton = Modifier.size(44.dp)
    val colores = IconButtonDefaults.outlinedIconButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedIconButton(onClick = { onCantidad(cantidad - 1) }, enabled = puedeMenos, modifier = boton, colors = colores) {
            Icon(Icons.Default.Remove, contentDescription = menos, modifier = Modifier.size(20.dp))
        }
        Text(
            text = "$cantidad",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 44.dp),
        )
        OutlinedIconButton(onClick = { onCantidad(cantidad + 1) }, enabled = puedeMas, modifier = boton, colors = colores) {
            Icon(Icons.Default.Add, contentDescription = mas, modifier = Modifier.size(20.dp))
        }
    }
}
