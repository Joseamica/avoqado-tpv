package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing

/**
 * hz:9a3fa1e1:D4 (22-dic): el cascarón de las hojas de Mesas. Se abre a toda la altura que pida su contenido (a media altura escondía las
 * opciones de abajo) y el botón que confirma se queda fijo: lo que se desliza es la lista ([contenido] con `weight(1f, fill = false)`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HojaDeMesas(
    titulo: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    explicacion: String? = null,
    /** La acción va en camino: la hoja no se cierra. Si se escondía, su ventana transparente seguía tapando la pantalla sin decir nada. */
    ocupada: Boolean = false,
    boton: (@Composable () -> Unit)? = null,
    contenido: @Composable ColumnScope.() -> Unit,
) {
    val vaEnCamino by rememberUpdatedState(ocupada)
    val estado = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = remember { { valor: SheetValue -> valor != SheetValue.Hidden || !vaEnCamino } },
    )
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = estado, modifier = modifier) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = Spacing.Space4).padding(bottom = Spacing.Space4)) {
            Text(titulo, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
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

/** Un aviso centrado con su botón para volver a intentar. */
@Composable
internal fun AvisoConReintento(texto: String, boton: String, onClick: () -> Unit, conNube: Boolean = false) {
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
        Spacer(Modifier.height(Spacing.Space2))
        TextButton(onClick = onClick) {
            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(boton, modifier = Modifier.padding(start = Spacing.Space2))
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
