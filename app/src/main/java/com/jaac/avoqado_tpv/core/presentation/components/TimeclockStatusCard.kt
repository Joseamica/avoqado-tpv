package com.jaac.avoqado_tpv.core.presentation.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.timeclock.data.Asistencia
import com.jaac.avoqado_tpv.features.timeclock.data.HORA_DE_LA_CHECADA
import com.jaac.avoqado_tpv.features.timeclock.data.elDiaYLaHora
import com.jaac.avoqado_tpv.features.timeclock.data.laHora
import com.jaac.avoqado_tpv.features.timeclock.data.local.ENTRADA
import com.jaac.avoqado_tpv.features.timeclock.data.local.SALIDA
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

/** Lo que se está preguntando, con el turno que la persona vio al tocar. */
private data class PreguntaDeChecada(val accion: String, val turno: String, val mensaje: String)

/**
 * La asistencia de quien está adentro, en Inicio.
 *
 * Con turno abierto no es un botón: quien la tocaba para verla se marcaba la salida. La salida va en el suyo y pregunta antes (hz:47a60776:D2). Sin
 * conexión enseña lo último que supo esta terminal, y deja decir que no es así.
 *
 * @param onChecar `ENTRADA` o `SALIDA`, y el turno que la persona vio (vacío si no vio ninguno)
 * @param alPreguntar lo que hay que poner al día antes de confirmar; se espera a lo más [TOPE_AL_PREGUNTAR_MS]
 */
@Composable
fun TimeclockStatusCard(
    asistencia: Asistencia,
    isLoading: Boolean,
    onChecar: (accion: String, turno: String) -> Unit,
    modifier: Modifier = Modifier,
    zona: ZoneId = VenueTimeZone.MEXICO,
    alPreguntar: suspend () -> Unit = {}
) {
    var pregunta by remember { mutableStateOf<PreguntaDeChecada?>(null) }
    pregunta?.let {
        ConfirmarChecada(
            accion = it.accion,
            mensaje = it.mensaje,
            alPreguntar = alPreguntar,
            onCancelar = { pregunta = null },
            onConfirmar = { if (pregunta != null) { pregunta = null; onChecar(it.accion, it.turno) } } // un segundo toque ya no la encuentra abierta
        )
    }

    if (isLoading) {
        // Simple loading placeholder
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "Cargando asistencia...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
        }
        return
    }

    val turno = asistencia.turno?.takeIf { it.isClockedIn } // también en descanso: sigue dentro y lo que le toca es la salida

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (turno != null)
                MaterialTheme.avoqadoColors.statusSuccess.copy(alpha = 0.1f)
            else
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = turno == null) { onChecar(ENTRADA, "") }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (turno != null) {
                    // Green dot indicator
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.avoqadoColors.statusSuccess,
                        modifier = Modifier.size(10.dp)
                    ) {}
                    Spacer(modifier = Modifier.width(10.dp))

                    // Status label
                    Text(
                        text = if (turno.isOnBreak) "EN DESCANSO" else "TRABAJANDO",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.avoqadoColors.statusSuccess,
                        letterSpacing = 0.5.sp
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    // Real-time elapsed timer
                    ElapsedTimer(startTime = turno.clockInTime, zona = zona)
                } else {
                    // Not clocked in
                    Icon(
                        imageVector = Icons.Default.AccessTime,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Sin registro de entrada",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Toca para registrar",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (turno != null) {
                RenglonDeAsistencia(
                    texto = "Entrada: ${turno.clockInTime.format(HORA_DE_LA_CHECADA)}",
                    boton = "Registrar salida",
                    color = MaterialTheme.colorScheme.error,
                    onClick = { pregunta = PreguntaDeChecada(SALIDA, turno.id, "Entraste a ${turno.clockInTime.laHora()}") }
                )
            }
            when {
                asistencia.porEnviar -> Text(
                    text = "Por enviar: se manda sola.",
                    modifier = Modifier.padding(start = 36.dp, end = 16.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // Pudo checar en otro aparato mientras ésta no tenía red.
                asistencia.sinConexion -> RenglonDeAsistencia(
                    texto = "Sin conexión: es lo último que supo esta terminal. ¿No es así?",
                    boton = if (turno != null) "Marcar entrada" else "Marcar salida",
                    color = MaterialTheme.colorScheme.primary,
                    onClick = {
                        val sinSalida = asistencia.sinSalida
                        pregunta = when {
                            // El descanso sólo lo termina la tablet: otra entrada no.
                            turno != null && turno.isOnBreak -> PreguntaDeChecada(
                                ENTRADA, "", "Esta terminal te tiene en descanso, y otra entrada no lo termina. Tu regreso se marca en el reloj checador de la tablet."
                            )
                            turno != null -> PreguntaDeChecada(ENTRADA, "", "Esta terminal te tiene trabajando desde ${turno.clockInTime.laHora()}")
                            sinSalida != null -> PreguntaDeChecada(SALIDA, sinSalida.id, "Entraste el ${sinSalida.clockInTime.elDiaYLaHora()}")
                            else -> PreguntaDeChecada(SALIDA, "", "Esta terminal no sabe a qué hora entraste.")
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun RenglonDeAsistencia(texto: String, boton: String, color: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 36.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = texto,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(text = boton, fontWeight = FontWeight.SemiBold, color = color)
        }
    }
}

/** Una checada que el SERVIDOR no aceptó, o que llegó a un turno ya cerrado. Se queda hasta que su persona la lea. */
@Composable
fun AvisoDeLaChecada(texto: String, onEntendido: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Text(
            text = texto,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
        TextButton(onClick = onEntendido, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
            Text(text = "Entendido", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

private const val TOPE_AL_PREGUNTAR_MS = 3_000L

/** La salida pregunta siempre: aquí no pide clave, y un toque de más sólo lo corregía el gerente (hz:47a60776:D2). */
@Composable
fun ConfirmarChecada(accion: String, mensaje: String, alPreguntar: suspend () -> Unit, onCancelar: () -> Unit, onConfirmar: () -> Unit) {
    var lista by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withTimeoutOrNull(TOPE_AL_PREGUNTAR_MS) { alPreguntar() }
        lista = true
    }
    val cual = if (accion == SALIDA) "salida" else "entrada"
    AvoqadoDialog(
        title = "¿Registrar tu $cual?",
        message = mensaje,
        onDismiss = onCancelar,
        confirmText = "Registrar $cual",
        dismissText = "Cancelar",
        onConfirm = onConfirmar,
        confirmEnabled = lista
    )
}

/**
 * Real-time elapsed timer that updates every second.
 * Shows format HH:MM:SS in monospace font.
 */
@Composable
private fun ElapsedTimer(startTime: LocalDateTime, zona: ZoneId) {
    var elapsedSeconds by remember { mutableLongStateOf(0L) }

    LaunchedEffect(startTime, zona) {
        while (true) {
            val now = LocalDateTime.now(zona)
            val duration = Duration.between(startTime, now)
            elapsedSeconds = duration.seconds.coerceAtLeast(0)
            delay(1000)
        }
    }

    val hours = elapsedSeconds / 3600
    val minutes = (elapsedSeconds % 3600) / 60
    val seconds = elapsedSeconds % 60

    Text(
        text = String.format("%02d:%02d:%02d", hours, minutes, seconds),
        style = MaterialTheme.typography.titleMedium.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        ),
        color = MaterialTheme.avoqadoColors.statusSuccess
    )
}
