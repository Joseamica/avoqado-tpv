package com.jaac.avoqado_tpv.features.payment.presentation.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.jaac.avoqado_tpv.features.ordering.domain.AVISO_NOMBRE_REPETIDO
import com.jaac.avoqado_tpv.features.ordering.domain.Customer

/**
 * A dónde se va el ticket cuando el campo no lo dice (hz:e255fb63:D1): el [dato] («correo» o «teléfono») de [cliente] está guardado y esta
 * persona no lo ve, o de verdad no lo tiene. null = no hay nada que aclarar.
 */
internal fun notaDelDestino(cliente: Customer?, dato: String, oculto: Boolean, escrito: String): String? = when {
    cliente == null -> null
    oculto -> "Se manda al $dato de ${cliente.displayName}. Si escribes otro, se manda a ese."
    escrito.isBlank() -> "${cliente.displayName} no tiene $dato guardado. Escríbelo aquí."
    else -> null
}

/** Sin buscador, de quién es el correo o el teléfono que ya viene puesto. */
internal fun deQuienEsLaVenta(cliente: Customer): String = "Cliente de la venta: ${cliente.displayName}"

@Composable
internal fun NotaDelDestino(nota: String?) {
    if (nota == null) return
    Text(
        text = nota,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun AvisoDeNombreRepetido() = Text(
    text = AVISO_NOMBRE_REPETIDO,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)
