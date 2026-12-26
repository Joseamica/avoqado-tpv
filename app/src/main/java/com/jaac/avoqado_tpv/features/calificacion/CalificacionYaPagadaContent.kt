package com.jaac.avoqado_tpv.features.calificacion

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoRatingInput
import com.jaac.avoqado_tpv.core.presentation.components.rememberQrBitmapPainter
import com.jaac.avoqado_tpv.features.tables.presentation.sinDobleToque
import com.jaac.avoqado_tpv.features.tables.presentation.sinToquesDeAntes

/**
 * Pregunta por [ticket] y da lo que se pinta en lugar del QR de «Pago aprobado», o `null` mientras no haya pregunta. Se llama desde que hay
 * éxito, aunque siga la animación: así la pregunta suele estar lista cuando aparece la pantalla.
 */
@Composable
fun preguntaYaPagada(ticket: String?, viewModel: CalificacionViewModel = hiltViewModel()): (@Composable (ticketUrl: String?) -> Unit)? {
    LaunchedEffect(ticket) { ticket?.let(viewModel::preguntar) }
    val estado by viewModel.estado.collectAsStateWithLifecycle()
    val calificacion = estado?.takeIf { it.sePregunta && it.ticket == ticket } ?: return null
    return { ticketUrl -> CalificacionYaPagadaContent(calificacion, ticketUrl, viewModel::calificar, viewModel::motivo) }
}

/** La pregunta, las estrellas y el QR (del ticket o, con 5, de Google). Con 1 a 3, los motivos ocupan el lugar del QR. */
@Composable
fun CalificacionYaPagadaContent(
    calificacion: Calificacion,
    ticketUrl: String?,
    onEstrellas: (Int) -> Unit,
    onMotivo: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // El seguro de Mesas (hz:9a3fa1e1:D4): un toque que ya venía de antes de que el motivo saliera o se moviera no lo elige.
    Column(
        modifier = modifier.fillMaxWidth().sinDobleToque(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = when {
                calificacion.estrellas == 0 -> "¿Cómo te atendimos?"
                calificacion.pideMotivo -> "¿Qué podemos mejorar?"
                calificacion.aGoogle != null -> "¡Gracias! ¿Nos ayudas en Google?"
                else -> "¡Gracias!"
            },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        AvoqadoRatingInput(rating = calificacion.estrellas, onRatingChange = onEstrellas, enabled = !calificacion.enviada)
        // Sin QR, el lugar de los motivos se guarda desde el principio: el ticket de la Nexgo va centrado y, si creciera, las estrellas
        // subirían y el siguiente toque del cliente caería en un motivo.
        val visible = calificacion.pideMotivo
        if (visible || (ticketUrl == null && !calificacion.enviada)) {
            calificacion.motivos.chunked(2).forEach { par ->
                Row(
                    Modifier.fillMaxWidth().then(if (visible) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    par.forEach { motivo ->
                        OutlinedButton(
                            onClick = { onMotivo(motivo) },
                            enabled = visible,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(8.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp).sinToquesDeAntes(visible),
                        ) {
                            Text(motivo, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        } else {
            val google = calificacion.aGoogle
            (google ?: ticketUrl)?.let { liga ->
                Qr(liga, if (google != null) "Código QR para calificar en Google" else "Código QR del ticket")
                Text(
                    text = when {
                        google != null -> "Escanea con tu celular"
                        calificacion.enElTicket && calificacion.estrellas == 0 -> "O escanea tu ticket y califica desde tu celular"
                        else -> "Escanea para ver tu ticket"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Qr(liga: String, descripcion: String) {
    val forma = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier.size(148.dp).clip(forma).background(Color.White).border(4.dp, MaterialTheme.colorScheme.outline, forma),
        contentAlignment = Alignment.Center,
    ) {
        Image(rememberQrBitmapPainter(content = liga, size = 124.dp, padding = 0.dp), descripcion, Modifier.size(124.dp))
    }
}
