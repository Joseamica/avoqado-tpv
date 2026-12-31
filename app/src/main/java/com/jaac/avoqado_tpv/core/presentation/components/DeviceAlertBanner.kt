package com.jaac.avoqado_tpv.core.presentation.components

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.FranjaAmarilla
import com.jaac.avoqado_tpv.core.presentation.theme.FranjaAzul
import com.jaac.avoqado_tpv.core.presentation.theme.FranjaNaranja
import com.jaac.avoqado_tpv.core.presentation.theme.FranjaRoja
import com.jaac.avoqado_tpv.core.presentation.theme.FranjaVerde
import com.jaac.avoqado_tpv.core.presentation.viewmodels.AlertColor
import com.jaac.avoqado_tpv.core.presentation.viewmodels.ConnectionRetryState
import com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceAlert
import com.jaac.avoqado_tpv.core.presentation.viewmodels.getAlertColor
import com.jaac.avoqado_tpv.core.util.NetworkType

/**
 * Device Alert Banner
 *
 * Displays device health alerts following Square/Toast/Shopify POS patterns.
 *
 * **Design Pattern:**
 * - Single banner showing the most critical alert
 * - Badge showing count of additional alerts
 * - Expandable to show all alerts
 * - Color-coded by severity (red/orange/yellow)
 *
 * **Usage:**
 * ```kotlin
 * val alerts by deviceHealthViewModel.activeAlerts.collectAsStateWithLifecycle()
 * val isExpanded by deviceHealthViewModel.isExpanded.collectAsStateWithLifecycle()
 *
 * DeviceAlertBanner(
 *     alerts = alerts,
 *     isExpanded = isExpanded,
 *     onToggleExpand = { deviceHealthViewModel.toggleExpanded() },
 *     onDismiss = { alert -> deviceHealthViewModel.dismissAlert(alert) }
 * )
 * ```
 */
@Composable
fun DeviceAlertBanner(
    alerts: List<DeviceAlert>,
    isExpanded: Boolean = false,
    onToggleExpand: () -> Unit = {},
    onDismiss: (DeviceAlert) -> Unit = {},
    onRetry: (DeviceAlert) -> Unit = {}, // Recibe la alerta tocada: el mismo botón sirve a conexión y a pagos
    onUpdate: () -> Unit = {}, // For update alerts (UpdateAvailable)
    /**
     * Ciclo del reintento de conexion. Idle por defecto, para que cualquier otro
     * llamador (y los @Preview) sigan viendo el banner de siempre.
     */
    retryState: ConnectionRetryState = ConnectionRetryState.Idle,
    /** hz:15ec4b14:D11: la tarjeta aprobada que sigue sólo en la terminal; null = ninguna. */
    loCobrado: String? = null,
    modifier: Modifier = Modifier
) {
    // Al quitarse se encoge con lo último que decía: desapareciendo de golpe, lo de abajo saltaba.
    val ultimas = remember { arrayOf(alerts) }
    if (alerts.isNotEmpty()) ultimas[0] = alerts
    // «Conectado» mide lo mismo que el aviso que reemplaza, también con la letra grande.
    val densidad = LocalDensity.current
    var altoDelAviso by remember { mutableStateOf(ALTO_DE_LA_FRANJA) }

    AnimatedVisibility(
        visible = alerts.isNotEmpty(),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier
    ) {
        val visibles = ultimas[0]
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            visibles.forEachIndexed { i, alert ->
                if (i == 0 || isExpanded) {
                    AlertBannerRow(
                        modifier = when {
                            alert is DeviceAlert.Conectado -> Modifier.heightIn(min = altoDelAviso)
                            i == 0 -> Modifier.onSizeChanged { altoDelAviso = with(densidad) { it.height.toDp() } }
                            else -> Modifier
                        },
                        alert = alert,
                        additionalCount = if (i == 0) visibles.size - 1 else 0,
                        isExpanded = isExpanded,
                        onToggleExpand = onToggleExpand,
                        onDismiss = if (alert.priority > 2) {{ onDismiss(alert) }} else null,
                        onRetry = if (alert.isRetryable) {{ onRetry(alert) }} else null,
                        onUpdate = if (alert is DeviceAlert.UpdateAvailable) onUpdate else null,
                        retryState = retryState,
                        loCobrado = loCobrado,
                    )
                }
            }
        }
    }
}

/**
 * Mensaje y descripción del banner. El reemplazo de «Reintentar» sólo aplica a NoInternet/ServerDown.
 *
 * 🔴 Mientras hay un reintento en curso, el banner CUENTA cómo va: antes el único aviso era un Toast que
 * anunciaba el intento y jamás decía cómo terminó. Acotado a las alertas de CONEXIÓN: `onRetry` también
 * existe en el banner de pagos pendientes, y sin el filtro «No se pudo conectar» quedaba pegado sobre un
 * banner que hablaba de dinero. WifiSinSalida tampoco lo lleva: su texto ya dice qué hacer.
 */
internal fun textoDelBanner(alert: DeviceAlert, retryState: ConnectionRetryState, loCobrado: String? = null): Pair<String, String> {
    val (mensaje, abajo) = when (alert) {
        is DeviceAlert.UpdateAvailable -> alert.message to alert.description
        is DeviceAlert.NoInternet -> alert.message to alert.description
        is DeviceAlert.Conectado -> alert.message to ""
        is DeviceAlert.BatteryCritical -> alert.message to alert.description
        is DeviceAlert.ServerDown -> alert.message to alert.description
        is DeviceAlert.WifiSinSalida -> alert.message to alert.description
        is DeviceAlert.AprobadoPorSubir -> alert.message to ""
        is DeviceAlert.SlowConnection -> alert.message to alert.description
        is DeviceAlert.PendingPayments -> alert.message to alert.description
        is DeviceAlert.BatteryLow -> alert.message to alert.description
        is DeviceAlert.StorageLow -> alert.message to alert.description
        is DeviceAlert.WeakWifi -> alert.message to alert.description
        is DeviceAlert.MemoryLow -> alert.message to alert.description
    }
    // hz:15ec4b14:D11: una tarjeta aprobada que no ha subido se nombra aquí: es lo único que evita cobrarla otra vez al salir de su pantalla.
    // «1 pago fallido» junto a «Cobro aprobado» se contradice: lo que falló fue subirlo. El fallo de OTRO cobro conserva su aviso.
    val titulo = if (loCobrado != null && alert is DeviceAlert.PendingPayments && alert.sonLoCobrado && alert.failedCount > 0) "Falta subir lo cobrado" else mensaje
    val base = titulo to when {
        loCobrado == null -> abajo
        alert is DeviceAlert.WifiSinSalida -> "$loCobrado\n$abajo"
        alert is DeviceAlert.NoInternet || alert is DeviceAlert.ServerDown || alert is DeviceAlert.AprobadoPorSubir ||
            (alert is DeviceAlert.PendingPayments && alert.sonLoCobrado) -> loCobrado
        else -> abajo
    }
    // Sólo cambia el título: lo de abajo (qué pasa con lo cobrado) sigue siendo cierto y la franja no cambia de alto.
    return when {
        alert !is DeviceAlert.NoInternet && alert !is DeviceAlert.ServerDown -> base
        retryState is ConnectionRetryState.Retrying -> "Reconectando…" to base.second
        retryState is ConnectionRetryState.Failed -> "No se pudo conectar" to base.second
        else -> base
    }
}

/** Fondo y letra de la franja, iguales en los dos temas: la letra se tiene que leer (4.5:1 o más) sobre su color. */
internal fun coloresDeLaFranja(color: AlertColor): Pair<Color, Color> = when (color) {
    AlertColor.UPDATE -> FranjaAzul to Color.White
    AlertColor.OK -> FranjaVerde to Color.White
    AlertColor.CRITICAL -> FranjaRoja to Color.White
    AlertColor.WARNING -> FranjaNaranja to Color.White
    AlertColor.CAUTION -> FranjaAmarilla to Color(0xFF1C1C1C)
}

/** El mínimo para tocar «Reintentar», y lo justo para los dos renglones (20 + 16 + 8). */
private val ALTO_DE_LA_FRANJA = 44.dp

/**
 * Single alert banner row
 */
@Composable
private fun AlertBannerRow(
    modifier: Modifier,
    alert: DeviceAlert,
    additionalCount: Int,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onDismiss: (() -> Unit)?,
    onRetry: (() -> Unit)? = null, // For connection alerts
    onUpdate: (() -> Unit)? = null, // For update alerts
    retryState: ConnectionRetryState = ConnectionRetryState.Idle,
    loCobrado: String? = null,
) {
    val (fondo, letra) = coloresDeLaFranja(alert.getAlertColor())

    val icon = when (alert) {
        is DeviceAlert.UpdateAvailable -> Icons.Default.SystemUpdate
        is DeviceAlert.NoInternet -> Icons.Default.WifiOff
        is DeviceAlert.Conectado -> Icons.Default.CheckCircle
        is DeviceAlert.BatteryCritical -> Icons.Default.BatteryAlert
        is DeviceAlert.ServerDown -> Icons.Default.CloudOff
        is DeviceAlert.WifiSinSalida -> Icons.Default.SignalWifiStatusbarConnectedNoInternet4
        is DeviceAlert.AprobadoPorSubir -> Icons.Default.Sync
        is DeviceAlert.SlowConnection -> Icons.Default.Speed
        is DeviceAlert.PendingPayments -> Icons.Default.Sync
        is DeviceAlert.BatteryLow -> Icons.Default.Battery2Bar
        is DeviceAlert.StorageLow -> Icons.Default.Storage
        is DeviceAlert.WeakWifi -> if (alert.networkType == NetworkType.CELLULAR) Icons.Default.SignalCellularAlt else Icons.Default.SignalWifiStatusbarConnectedNoInternet4
        is DeviceAlert.MemoryLow -> Icons.Default.Memory
    }

    // Ruedita: sólo en las alertas de CONEXIÓN (ver textoDelBanner).
    val isRetrying = retryState is ConnectionRetryState.Retrying &&
        (alert is DeviceAlert.NoInternet || alert is DeviceAlert.ServerDown)
    val (message, description) = textoDelBanner(alert, retryState, loCobrado)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(fondo)
            .then(if (additionalCount > 0) Modifier.clickable(onClick = onToggleExpand) else Modifier)
            .heightIn(min = ALTO_DE_LA_FRANJA)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isRetrying) {
            CircularProgressIndicator(color = letra, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        } else {
            Icon(imageVector = icon, contentDescription = null, tint = letra, modifier = Modifier.size(18.dp))
        }
        // TalkBack lee el aviso cuando cambia, sin cortar lo que está leyendo.
        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(text = message, style = MaterialTheme.typography.labelLarge, color = letra, fontWeight = FontWeight.SemiBold)
            if (description.isNotEmpty()) {
                Text(text = description, style = MaterialTheme.typography.labelSmall, color = letra)
            }
        }

        // Cuántos avisos más hay; tocar la franja los abre.
        if (additionalCount > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Text(
                    text = "+$additionalCount",
                    style = MaterialTheme.typography.labelMedium,
                    color = letra,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (isExpanded) "Ver menos avisos" else "Ver más avisos",
                    tint = letra,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // enabled=false mientras sondea: sin esto, cada toque arranca otro
        // ciclo y el ultimo gana — el mismo doble-toque que ya nos costo un bug.
        if (onRetry != null) BotonDeLaFranja("Reintentar", letra, onRetry, enabled = !isRetrying)
        if (onUpdate != null) BotonDeLaFranja("Actualizar", letra, onUpdate)

        // Dismiss button (only for non-critical alerts)
        if (onDismiss != null) {
            IconButton(onClick = onDismiss, modifier = Modifier.size(ALTO_DE_LA_FRANJA)) {
                Icon(imageVector = Icons.Default.Close, contentDescription = "Descartar", tint = letra, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Se toca en todo el alto de la franja; lo que se ve es la pastilla. Con contorno y no rellena: así la letra se lee igual que en la franja. */
@Composable
private fun BotonDeLaFranja(texto: String, letra: Color, onClick: () -> Unit, enabled: Boolean = true) {
    val tinta = letra.copy(alpha = if (enabled) 1f else 0.5f)
    Box(
        modifier = Modifier
            .heightIn(min = ALTO_DE_LA_FRANJA)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = texto,
            style = MaterialTheme.typography.labelMedium,
            color = tinta,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.border(1.dp, tinta, RoundedCornerShape(14.dp)).padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 600)
@Composable
private fun DeviceAlertBannerCriticalPreview() {
    AvoqadoTheme {
        DeviceAlertBanner(
            alerts = listOf(DeviceAlert.BatteryCritical(8))
        )
    }
}

@Preview(showBackground = true, widthDp = 600)
@Composable
private fun DeviceAlertBannerWarningPreview() {
    AvoqadoTheme {
        DeviceAlertBanner(
            alerts = listOf(DeviceAlert.BatteryLow(15))
        )
    }
}

@Preview(showBackground = true, widthDp = 600)
@Composable
private fun DeviceAlertBannerCautionPreview() {
    AvoqadoTheme {
        DeviceAlertBanner(
            alerts = listOf(DeviceAlert.WeakWifi(1))
        )
    }
}

@Preview(showBackground = true, widthDp = 600)
@Composable
private fun DeviceAlertBannerMultipleCollapsedPreview() {
    AvoqadoTheme {
        DeviceAlertBanner(
            alerts = listOf(
                DeviceAlert.BatteryCritical(8),
                DeviceAlert.StorageLow(0.5f),
                DeviceAlert.WeakWifi(1)
            ),
            isExpanded = false
        )
    }
}

@Preview(showBackground = true, widthDp = 600)
@Composable
private fun DeviceAlertBannerMultipleExpandedPreview() {
    AvoqadoTheme {
        DeviceAlertBanner(
            alerts = listOf(
                DeviceAlert.BatteryCritical(8),
                DeviceAlert.StorageLow(0.5f),
                DeviceAlert.WeakWifi(1)
            ),
            isExpanded = true
        )
    }
}

@Preview(showBackground = true, widthDp = 600)
@Composable
private fun DeviceAlertBannerStoragePreview() {
    AvoqadoTheme {
        DeviceAlertBanner(
            alerts = listOf(DeviceAlert.StorageLow(0.3f))
        )
    }
}

// Lo que más se ve en el turno: sin internet, reintentando, sin poder, y al volver. Las cuatro miden lo mismo.
@Preview(showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun DeviceAlertBannerSinInternetPreview() {
    AvoqadoTheme {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DeviceAlertBanner(alerts = listOf(DeviceAlert.NoInternet))
            DeviceAlertBanner(alerts = listOf(DeviceAlert.NoInternet), retryState = ConnectionRetryState.Retrying)
            DeviceAlertBanner(alerts = listOf(DeviceAlert.ServerDown), retryState = ConnectionRetryState.Failed)
            DeviceAlertBanner(alerts = listOf(DeviceAlert.Conectado))
            DeviceAlertBanner(alerts = listOf(DeviceAlert.ServerDown, DeviceAlert.PendingPayments(1, 0)), isExpanded = true)
            DeviceAlertBanner(alerts = listOf(DeviceAlert.SlowConnection(6_000)))
        }
    }
}

// PAX A910S (360x640 dp): el texto largo del WiFi sin salida tiene que caber sin botón de reintento.
@Preview(showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun DeviceAlertBannerWifiSinSalidaPreview() {
    AvoqadoTheme {
        Column {
            DeviceAlertBanner(alerts = listOf(DeviceAlert.WifiSinSalida(reiniciando = false)))
            Spacer(modifier = Modifier.height(8.dp))
            DeviceAlertBanner(alerts = listOf(DeviceAlert.WifiSinSalida(reiniciando = true)))
        }
    }
}

@Preview(showBackground = true, widthDp = 600)
@Composable
private fun DeviceAlertBannerMemoryPreview() {
    AvoqadoTheme {
        DeviceAlertBanner(
            alerts = listOf(DeviceAlert.MemoryLow(50))
        )
    }
}
