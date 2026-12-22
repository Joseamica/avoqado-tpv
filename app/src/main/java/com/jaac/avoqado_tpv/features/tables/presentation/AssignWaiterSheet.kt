package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.model.ActiveStaffMember

/**
 * «Cambiar mesero» (`ASSIGN_ORDER`) — la propina y la comisión cuelgan de `servedById` (ver
 * [TablesRepository.assignOrder][com.jaac.avoqado_tpv.features.tables.data.TablesRepository.assignOrder]), así que sólo se ofrece al personal
 * que ya marcó su entrada, nunca un campo de texto. Un toque basta: si se eligió mal, se elige otra vez.
 *
 * Vacío ≠ error: nadie ha marcado entrada (o quien usa la terminal no tiene permiso de ver la lista: ver
 * [com.jaac.avoqado_tpv.features.tables.data.api.dto.ActiveStaffResponse]).
 *
 * 🔴 A diferencia de [MoveTableSheet] y [MergeOrdersSheet], aquí sí se sigue enseñando la última lista cuando no se pudo releer ([stale]):
 * dársela a quien ya salió se corrige, y no dejar cambiarla estorba más. [unavailable] = nunca se pudo leer.
 */
@Composable
fun AssignWaiterSheet(
    staff: List<ActiveStaffMember>,
    /** Quién la atiende ahora: sale marcado y no se puede elegir. */
    atiendeId: String?,
    isLoading: Boolean,
    isAssigning: Boolean,
    unavailable: Boolean,
    stale: Boolean,
    onDismiss: () -> Unit,
    onSelect: (ActiveStaffMember) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HojaDeMesas(
        titulo = "Cambiar mesero",
        explicacion = if (isAssigning) "Cambiando de mesero…" else "La propina y la comisión de esta cuenta serán de quien elijas.",
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isAssigning,
    ) {
        ListaDeLaHoja(
            cargando = isLoading,
            fallo = "No se pudo cargar el personal. Revisa la conexión.".takeIf { unavailable },
            vacio = "Nadie ha marcado su entrada. Aquí sale quien ya la marcó.".takeIf { staff.isEmpty() },
            onRetry = onRetry,
        ) {
            if (stale) ListaVieja(onRetry)
            LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
                items(staff, key = { it.staffId }) { persona ->
                    val laAtiende = persona.staffId == atiendeId
                    RenglonDePersona(persona, laAtiende, enabled = !isAssigning && !laAtiende, onClick = { onSelect(persona) })
                }
            }
        }
    }
}

/** La lista es la última que se pudo leer: se dice, y se puede volver a pedir, sin quitar los renglones. */
@Composable
private fun ListaVieja(onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "No se pudo actualizar: puede faltar alguien.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry) { Text("Reintentar") }
    }
}

@Composable
private fun RenglonDePersona(persona: ActiveStaffMember, laAtiende: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(24.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = persona.name.ifBlank { "Sin nombre" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                persona.employeeCode?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            val nota = if (laAtiende) "La atiende ahora" else "En descanso".takeIf { persona.onBreak }
            nota?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun CambiarMeseroDeMuestra(staff: List<ActiveStaffMember>, stale: Boolean = false) {
    AvoqadoTheme {
        AssignWaiterSheet(
            staff = staff,
            atiendeId = "s1",
            isLoading = false,
            isAssigning = false,
            unavailable = false,
            stale = stale,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — con la lista vieja")
@Composable
private fun AssignWaiterSheetPreview() = CambiarMeseroDeMuestra(
    staff = listOf(
        ActiveStaffMember(staffId = "s1", name = "Fátima Flores", employeeCode = "EMP-001"),
        ActiveStaffMember(staffId = "s2", name = "Diego Ruiz", onBreak = true, employeeCode = "EMP-014"),
    ),
    stale = true,
)

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — nadie ha marcado entrada")
@Composable
private fun AssignWaiterSheetEmptyPreview() = CambiarMeseroDeMuestra(staff = emptyList())
