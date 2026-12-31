package com.jaac.avoqado_tpv.features.shift.presentation

import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.shift.data.repository.LocalShiftPage
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

@EntryPoint @InstallIn(SingletonComponent::class)
interface CajaPrinterEntryPoint { fun printerManager(): PrinterManager }

/** La misma tarjeta, conteo y papel se usan en Caja y kiosco. No mantiene otra verdad financiera. */
@Composable
fun LocalCajaContent(
    caja: CajaLocalPresentation,
    offline: Boolean,
    canClose: Boolean,
    canOpen: Boolean,
    needsDone: Boolean,
    onClose: () -> Unit,
    onOpen: () -> Unit,
    onDone: () -> Unit,
    onAdopt: () -> Unit,
    onReview: (String, Int) -> Unit,
    onHistory: (Int) -> Unit,
    history: LocalShiftPage?,
    zona: ZoneId,
    modifier: Modifier = Modifier,
    financialShift: com.jaac.avoqado_tpv.features.shift.domain.Shift? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var printError by remember(caja.session.localSessionId) { mutableStateOf<String?>(null) }
    var printing by remember(caja.session.localSessionId) { mutableStateOf(false) }
    var detailsExpanded by rememberSaveable(caja.session.localSessionId) { mutableStateOf(false) }
    val needsReview = caja.session.closeStatus == "REVIEW" || caja.session.openingStatus == "REVIEW"
    val isOpen = caja.session.localStatus == "OPEN"
    LazyColumn(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(16.dp)) {
        item {
          CajaCard {
            if (offline) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                Icon(Icons.Default.CloudOff, contentDescription = null, tint = MaterialTheme.avoqadoColors.offlineOrange,
                    modifier = Modifier.size(16.dp))
                Text("Sin conexión · guardado en este aparato", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.avoqadoColors.offlineOrange, modifier = Modifier.padding(start = 6.dp))
            }
            val (icon, tint) = caja.tono.iconoYColor()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
                Text(caja.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 10.dp))
            }
            caja.notice?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp))
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outline)
            // Cerrada, los montos son de la caja que se cerró, no de una nueva: se dice para que «$0.00» no se lea como el fondo de hoy.
            if (!isOpen) Text("ÚLTIMA CAJA", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
            caja.knownLines.dropLast(1).forEach { CajaLineRow(it) }
            Spacer(Modifier.height(20.dp))
            if (isOpen) {
                // Permisos 4d-3: sin la casilla se ve igual y pide el PIN de un gerente (ShiftViewModel.pedirCerrarCaja).
                Button(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError)) { Text("Cerrar caja") }
            } else if (needsDone) {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Listo") }
            } else {
                // D24: sin permiso ya no queda en gris: pide el PIN de un cajero o gerente (ShiftViewModel.openShift).
                Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary,
                        contentColor = MaterialTheme.colorScheme.onTertiary)) { Text("Abrir nueva caja") }
            }
            if (caja.canAdopt) OutlinedButton(onClick = onAdopt, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text("Usar la caja vinculada para nuevas ventas")
            }
            if (!canOpen && !isOpen && !needsDone) Text(TEXTO_PIN_PARA_ABRIR,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            if (needsReview) OutlinedButton(onClick = { onReview(caja.session.localSessionId, 0) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text("Revisar registros pendientes")
            }
            TextButton(onClick = { detailsExpanded = !detailsExpanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 4.dp)
                .semantics { stateDescription = if (detailsExpanded) "Expandido" else "Contraído" }) {
                Text(if (detailsExpanded) "Ocultar detalles" else "Ver detalles")
                Icon(if (detailsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
            }
          }
        }
        if (detailsExpanded) item {
          CajaCard {
                Text(caja.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                val metrics = financialShift?.financialDisplayLines()
                if (metrics == null) Text(caja.knownLines.last(), style = MaterialTheme.typography.bodyMedium) else {
                    Text("TOTALES CONFIRMADOS", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                    metrics.forEach { (label, value) -> CajaLineRow("$label: $value") }
                    Text("Efectivo esperado y diferencia: pendientes del corte", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
                if (!needsReview) OutlinedButton(onClick = { onReview(caja.session.localSessionId, 0) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Revisar registros pendientes")
                }
                OutlinedButton(enabled = !printing, onClick = {
                    val captured = caja
                    printing = true; printError = null
                    scope.launch {
                        try {
                            val printer = EntryPointAccessors.fromApplication(context.applicationContext, CajaPrinterEntryPoint::class.java).printerManager()
                            val result = withContext(Dispatchers.IO) { printer.printLocalShiftSummary(captured) }
                            printError = result.exceptionOrNull()?.message
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                          catch (error: Exception) { printError = "No se pudo imprimir. Vuelve a intentar." }
                        finally { printing = false }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text(if (printing) "Imprimiendo…" else "Imprimir resumen provisional") }
                TextButton(onClick = { onHistory(0) }) { Text("Historial de este aparato") }
          }
        }
        if (printError != null || (printing && !detailsExpanded)) item {
            printError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (printing && !detailsExpanded) Text("Imprimiendo resumen provisional…")
        }
        if (detailsExpanded) history?.let { page ->
            item { Text("${page.total} ${if (page.total == 1) "caja guardada" else "cajas guardadas"}" + if (page.sessions.isEmpty()) "" else " · ${page.offset + 1}-${page.offset + page.sessions.size}") }
            page.sessions.forEach { row -> item(key = row.localSessionId) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${formatDate(row.originalOpenedAt, zona)} · ${row.tituloDeCaja()}")
                        Text(row.startingCash?.let { "${if (row.openingKind == "REMOTE") "Fondo de la caja" else "Fondo capturado"}: ${CurrencyFormatter.format(it)}" } ?: "Fondo no disponible")
                        if (row.openingDisposition == "ADOPTED") Text(row.remoteStartingCash?.let {
                            "Fondo de la caja vinculada: ${CurrencyFormatter.format(it)}"
                        } ?: "Fondo de la caja vinculada no disponible")
                        when (row.cashReconciliationAction) {
                            "COUNTED" -> Text(row.countedCash?.let { "Conteo capturado: ${CurrencyFormatter.format(it)}" } ?: "Conteo no disponible")
                            "SKIPPED" -> Text("Cierre sin conteo")
                        }
                        TextButton(onClick = { onReview(row.localSessionId, 0) }) { Text("Revisar esta caja") }
                    }
                }
            } }
            item { Row {
                TextButton(enabled = page.offset > 0, onClick = { onHistory(page.offset - 20) }) { Text("Anterior") }
                TextButton(enabled = page.offset + page.sessions.size < page.total, onClick = { onHistory(page.offset + 20) }) { Text("Siguiente") }
            } }
        }
    }
}

/** Ícono y color del título de la caja: el mismo en la franja del inicio y en la pantalla Caja. */
@Composable
fun TonoDeCaja.iconoYColor(): Pair<ImageVector, Color> = when (this) {
    TonoDeCaja.ABIERTA -> Icons.Default.CheckCircle to MaterialTheme.colorScheme.tertiary
    TonoDeCaja.CERRADA -> Icons.Default.Lock to MaterialTheme.colorScheme.onSurfaceVariant
    TonoDeCaja.ATENCION -> Icons.Default.Warning to MaterialTheme.avoqadoColors.statusWarning
}

/** La tarjeta de la pantalla Caja: mismo fondo, borde y radio que las tarjetas del inicio. */
@Composable
private fun CajaCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) { Column(Modifier.padding(20.dp), content = content) }
}

/**
 * «Fondo capturado: $50.00» se pinta como renglón: concepto a la izquierda y monto a la derecha. Para lectores de pantalla (y las
 * pruebas) el renglón se sigue leyendo como el texto completo. Un texto sin «: » («Cierre sin conteo») va solo.
 */
@Composable
private fun CajaLineRow(line: String) {
    val cut = line.indexOf(": ")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clearAndSetSemantics { text = AnnotatedString(line) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (cut < 0) line else line.substring(0, cut), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (cut >= 0) Text(line.substring(cut + 2), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * Lo que dice cada renglón de «Registros de esta caja» (lo que el cierre espera).
 *
 * D24 (soporte por WhatsApp, 18-nov): el efectivo de Mesas que el cierre espera puede estar EN ESPERA (sube solo al volver la conexión)
 * o RECHAZADO por el SERVIDOR (el billete está en el cajón y no se registró: la caja se queda detenida a propósito,
 * `LocalShiftObligation`, hasta que un gerente lo resuelve en Mesas › «Acciones rechazadas»). El renglón no distingue los dos casos,
 * así que el texto sirve para ambos y dice dónde se resuelve; antes sólo decía «pendiente de registro» y la cajera no sabía qué hacer.
 */
internal fun textoDelPendienteDelCierre(owner: String): String = when (owner) {
    "CRYPTO" -> "Pago cripto pendiente de confirmación"
    "ATTEMPT", "REMOTE", "MOTOR" -> "Operación pendiente de resolver; no vuelvas a cobrarla"
    "REFUND" -> "Reembolso pendiente de registro o revisión"
    "TABLE_CASH" -> "Efectivo de Mesas sin registrar: si no sube solo al volver la conexión, lo resuelve un gerente en Mesas › «Acciones rechazadas»"
    else -> "Pago pendiente de registro o revisión"
}

/** hz:876d904b:D1 · El renglón de un reembolso que no se pudo registrar para siempre: cuánto, por qué y que NO se repita. */
internal fun textoDelReembolsoEnElCierre(rechazado: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund): String =
    "Reembolso de ${CurrencyFormatter.format(rechazado.amount)}. " +
        textoDelReembolsoRechazado(rechazado.lastError)

@Composable
fun LocalCajaReviewDialog(review: LocalCajaReview, avisoDeLaApertura: String?, onDismiss: () -> Unit, onPage: (Int) -> Unit,
    onCash: (Long) -> Unit, onCrypto: (String) -> Unit, onRetry: () -> Unit, onRefundSeen: (String) -> Unit = {}) {
    AlertDialog(onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false), // en «Consultando…» se encoge y el segundo toque caía fuera y la cerraba
        title = { Text("Registros de esta caja") },
        text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(if (review.busy) "Consultando…" else review.page?.let { "${it.total} ${if (it.total == 1) "registro" else "registros"} que el cierre espera" } ?: "Lista pendiente de confirmar") }
            // A quien no puede revisar la caja no se le pide el toque: el suyo no la manda (Opus código r2 #2).
            avisoDeLaApertura?.takeIf { review.error != TEXTO_SIN_PERMISO_DE_REVISAR }?.let { item { Text(it) } }
            review.error?.let { item { Text(it) } }
            review.page?.rows?.forEach { row -> item(key = "${row.owner}:${row.ownerId}") {
                Text(review.refundRejections[row.ownerId].takeIf { row.owner == "REFUND" } ?: textoDelPendienteDelCierre(row.owner))
                Text("Folio: ${row.ownerId}", style = MaterialTheme.typography.bodySmall)
                if (row.owner == "PAYMENT" && row.ownerId.toLongOrNull()?.let { it in review.cashEligible } == true)
                    TextButton(enabled = !review.busy, onClick = { row.ownerId.toLongOrNull()?.let(onCash) }) { Text("Efectivo: ya lo revisé") }
                // hz:876d904b:D2 · sólo el rechazado para siempre (el que trae su razón); el que va en camino sube solo.
                if (row.owner == "REFUND" && review.puedeLiberarReembolsos && row.ownerId in review.refundRejections)
                    TextButton(enabled = !review.busy, onClick = { onRefundSeen(row.ownerId) }) { Text("Ya lo vi — liberar el cierre") }
                if (row.owner == "CRYPTO") TextButton(enabled = !review.busy, onClick = { onCrypto(row.ownerId) }) { Text("Consultar esta operación") }
            } }
            review.page?.let { page -> item { Row {
                TextButton(enabled = !review.busy && page.offset > 0, onClick = { onPage(page.offset - 20) }) { Text("Anterior") }
                TextButton(enabled = !review.busy && page.offset + page.rows.size < page.total, onClick = { onPage(page.offset + 20) }) { Text("Siguiente") }
            } } }
        } },
        confirmButton = { TextButton(enabled = !review.busy, onClick = onRetry) { Text("Actualizar / enviar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Volver") } })
}

@Preview(widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun LocalCajaPendingWithBannerPreview() {
    val row = com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity(
        "c000000000000000000000001", "venue", "LOCAL", openingStatus = "PENDING",
        originalOpenedAt = "2026-10-28T10:00:00Z", startingCash = "50.00", openedByStaffId = "staff",
        localStatus = "CLOSED", closeOperationId = "c000000000000000000000002", closeStatus = "PENDING",
        countedCash = "72.00", cashReconciliationAction = "COUNTED", createdAt = 1, updatedAt = 1)
    val caja = CajaLocalPresentation(row, com.jaac.avoqado_tpv.features.shift.domain.LocalShiftSummary(
        java.math.BigDecimal("50.00"), java.math.BigDecimal("72.00"), "CLOSED", "PENDING", "PENDING", null))
    AvoqadoTheme {
        Column {
            com.jaac.avoqado_tpv.core.presentation.components.ShiftStatusBanner(null, true, onClick = {}, localCaja = caja)
            LocalCajaContent(caja, true, true, true, true, {}, {}, {}, {}, { _, _ -> }, {}, null, com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO)
        }
    }
}
