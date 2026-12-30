package com.jaac.avoqado_tpv.features.payment.presentation.angelpay

import androidx.activity.compose.BackHandler
import com.jaac.avoqado_tpv.core.printer.QrDelRecibo
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.components.rememberQrBitmapPainter
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.presentation.components.ReceiptPerforation
import com.jaac.avoqado_tpv.features.payment.presentation.components.ReceiptTicketBackground
import com.jaac.avoqado_tpv.features.payment.presentation.components.WhatsAppReceiptDialog
import com.jaac.avoqado_tpv.features.payment.presentation.components.receiptChromeFill
import com.jaac.avoqado_tpv.features.payment.presentation.letraDeLosBotonesDelTicket
import com.jaac.avoqado_tpv.features.verification.data.ProofSlot
import com.jaac.avoqado_tpv.features.verification.presentation.numberKind
import java.math.BigDecimal
import java.util.Locale

private const val PAX_A910S = "spec:width=720px,height=1280px,dpi=320"

/**
 * El pago con el que se manda el ticket («Email», «WhatsApp») y se abre en Pagos; null = esos botones no salen o van apagados.
 * hz:23711749:D2: una venta en efectivo puede constar registrada sin que esta terminal sepa su pago: mandarla fallaba siempre.
 */
internal fun pagoDelTicket(exito: AngelPayPaymentState.Success): String? =
    exito.receipt?.paymentId?.takeUnless { exito.isCash && it.isBlank() }

/**
 * Success content for AngelPay payments.
 *
 * Simplified version of Blumon's PaymentSuccessContent — same visual layout but without:
 * - Split payment "Continuar pagando"
 * - Kiosk auto-dismiss countdown
 * - Kitchen ticket printing
 * - Proof-of-sale verification
 * - Pay-later navigation
 *
 * Shown AFTER the PaymentApprovedScreen confetti animation completes.
 */
@Composable
fun AngelPaySuccessContent(
    state: AngelPayPaymentState.Success,
    showReceiptScreen: Boolean,
    /** La calificación ya pagado, con su QR: ocupa el lugar del QR y su texto. Recibe la liga del ticket (null = sin «Opciones de ticket»). */
    pregunta: (@Composable (ticketUrl: String?) -> Unit)? = null,
    showPrintButton: Boolean = true,
    onPrintReceipt: () -> Unit,
    /** hz:7a1c7b0b:D2: el ticket sigue en camino (espera la cuenta o la impresora): el botón dice «Imprimiendo…» y no se puede tocar. */
    isPrinting: Boolean = false,
    onSendReceiptEmail: (String) -> Unit = {},
    onSendReceiptWhatsApp: (String) -> Unit = {},
    isSendingReceipt: Boolean = false,
    onNavigateHome: () -> Unit,
    /**
     * Deep-link to the unified Pagos list, auto-opening the detail
     * bottom sheet for the just-recorded payment. Receives the
     * recorded paymentId. Button is hidden if the success state has no
     * receipt yet (offline / pre-recording edge case).
     */
    onViewInPayments: (paymentId: String) -> Unit = {},
    onStartNewPayment: () -> Unit,
    /**
     * Texto del boton principal. Espeja `resolveSuccessRouting` del riel Blumon
     * (PaymentScreen): la etiqueta debe decir a donde te lleva. Quien conoce el origen es
     * la capa de navegacion (`cameFromTables` / `cameFromCheckout`), asi que lo inyecta;
     * el caso serializado si lo sabe esta pantalla y lo resuelve abajo.
     *
     * Antes estaba FIJO en "Nuevo Cobro": al cobrar una mesa decia eso y te mandaba al
     * plano de mesas. El texto mentia sobre lo que iba a hacer.
     */
    newPaymentLabel: String = "Nuevo Pago",
    // 📸 Serialized (SIM) sale — post-payment proof-of-sale, mirrors Blumon's own
    // "Vinculación" flow exactly. Default off/false for a normal AngelPay payment, so
    // the success screen stays byte-identical (QR always shown) unless this is a SIM sale.
    isSerializedFlow: Boolean = false,
    isPortabilidad: Boolean = false,
    isUploadingProofOfSale: Boolean = false,
    proofOfSaleComplete: Boolean = false,
    onProofOfSalePhotoTaken: (photoPath: String, slot: ProofSlot, number: String?) -> Unit = { _, _, _ -> },
    onRetakeProofOfSalePhoto: (slot: ProofSlot) -> Unit = {},
    /** false = la venta todavía no tiene paymentId (quedó en cola): no se deja tomar una foto que no tendría a dónde ir. */
    canTakeProofOfSalePhoto: Boolean = true,
    /** Lo que pasa con las fotos (en cola, sin conexión, a la vista, o «sube desde Pendientes»). Sólo en el flujo serializado. */
    proofOfSaleMessage: String? = null,
    /** 📸 C7: pedir el número con la foto (interruptor features.linkingNumber), igual que la PAX. */
    linkingNumberEnabled: Boolean = false,
    /** 📸 C7: la pregunta de repetido al confirmar (null = sin pregunta: el servidor revisa al recibir). */
    numberCapture: com.jaac.avoqado_tpv.features.verification.presentation.NumberCaptureController? = null,
    /** 📸 C7: el número ya confirmado de la ranura en esta venta (rellena el campo al retomar). */
    proofNumber: (ProofSlot) -> String? = { null },
    /** 📸 C7: la verificación de esta venta si ya se conoce: number-check no choca consigo misma. */
    proofVerificationId: String? = null,
    /**
     * F-1 (spec §4.2): non-null ONLY for the [AngelPayPaymentState.Queued] case — the
     * card charged, but the backend record is still pending offline sync. Renders an
     * amber "don't recharge" note right under the amount breakdown. Null (default) for
     * a normal recorded [AngelPayPaymentState.Success], which stays byte-identical.
     */
    pendingSyncMessage: String? = null,
    /** D4: la cola ya subió esta venta; el aviso de [pendingSyncMessage] sale en verde con una palomita. */
    registroConfirmado: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val subtotalAmount = remember(state.amount) { state.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO }
    val tipAmount = remember(state.tipAmount) { state.tipAmount?.toBigDecimalOrNull() ?: BigDecimal.ZERO }
    val totalAmount = remember(subtotalAmount, tipAmount) { subtotalAmount.add(tipAmount) }

    val paymentId = pagoDelTicket(state)
    var showEmailDialog by remember { mutableStateOf(false) }
    var showWhatsAppDialog by remember { mutableStateOf(false) }
    // Mientras el SERVIDOR confirma el envío, su botón dice «Enviando…» (como «Imprimiendo…») y ninguno de los dos se toca (hz:828283a6:D10).
    var porWhatsApp by remember { mutableStateOf(false) }

    // 📸 Proof-of-sale local UI state (mirrors Blumon's PaymentScreen locals)
    var showProofOfSaleCamera by remember { mutableStateOf(false) }
    var currentPhotoLabel by remember { mutableStateOf(ProofSlot.VINCULACION) }
    var capturedPhotoPath by remember { mutableStateOf<String?>(null) }
    var viewingPhotoLabel by remember { mutableStateOf<ProofSlot?>(null) }
    val numberDrafts = remember { com.jaac.avoqado_tpv.features.verification.presentation.components.LinkingNumberDrafts() }
    var lineaPhotoPath by remember { mutableStateOf<String?>(null) }
    var portabilidadPhotoPath by remember { mutableStateOf<String?>(null) }

    // 🔙 Encargo f84e3a: con el cobro YA aprobado (o en cola), el «atrás» FÍSICO no tenía quién lo atendiera (esta pantalla se pinta
    // antes del BackHandler de AngelPayPaymentScreen) y el sistema regresaba a la entrada anterior: desde Cobrar, el MISMO carrito
    // lleno, y un segundo «Cobrar» creaba otra venta. Ahora hace lo mismo que el botón principal («Nuevo Pago», «Nueva Orden»,
    // «Nueva Venta», «Pedidos por pagar»), que lleva a un lugar NUEVO; con la cámara de la prueba de venta abierta, sólo la cierra.
    // Una sola vez (Codex r3 #2 y r4 #5): dos «atrás» seguidos, o el botón y luego «atrás», llegan aquí antes de que el recibo se
    // retire; en Mesas cada uno pediría liberar la mesa. Los botones de salida también lo encienden.
    var yaSalioPorAtras by remember { mutableStateOf(false) }
    BackHandler {
        when {
            showProofOfSaleCamera -> showProofOfSaleCamera = false
            yaSalioPorAtras -> Unit
            else -> {
                yaSalioPorAtras = true
                onStartNewPayment()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // ── Navigation header (Home | Nuevo Cobro | Transacciones) ───
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Home button (left)
            IconButton(
                onClick = { yaSalioPorAtras = true; onNavigateHome() },
                modifier = Modifier
                    .size(48.dp)
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(12.dp),
                    ),
            ) {
                Icon(
                    imageVector = Icons.Filled.Home,
                    contentDescription = "Inicio",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }

            // Boton principal (centro) — mismo tratamiento que el riel Blumon
            // (PaymentScreen, el boton de successRouting): `surface` como fondo, sin icono,
            // y el texto "Nuevo Pago". Sin `colors` caia al `primary` del tema y salia una
            // pastilla clara donde en la PAX es negra; y el icono de tienda no existe alla.
            // Los dos rieles deben verse igual: el cajero no deberia notar en cual terminal
            // esta parado.
            Button(
                onClick = { yaSalioPorAtras = true; onStartNewPayment() },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = receiptChromeFill(),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                // 🔴 El borde NO es adorno: sin el, el boton desaparece. Medido en la N86 a
                // lo ancho del encabezado: `surface` es (42,42,42) y esta pantalla YA se
                // asienta sobre `surface`, asi que el boton tenia CERO extension visible —
                // solo flotaba el texto. En Blumon se ve porque esa pantalla va sobre
                // `background` (#1C1C1C) y ahi si hay escalon de color. Mismo borde que sus
                // dos vecinos (los IconButton de Home y Pagos), que miden (56,56,56).
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
                    .height(48.dp),
            ) {
                // "Nueva Venta" lo decide esta pantalla porque `isSerializedFlow` vive aqui;
                // el resto (mesa / carrito / cobro rapido) lo inyecta la navegacion.
                Text(
                    text = if (isSerializedFlow) "Nueva Venta" else newPaymentLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            // "Ver en Pagos" button (right) — opens the unified Pagos list
            // with this payment's detail bottom sheet auto-opened, so the
            // operator can issue refunds or actions on the just-made
            // payment without hunting through history. Hidden if the
            // success state has no recorded paymentId yet (offline edge
            // case before backend recording completes).
            IconButton(
                onClick = { paymentId?.let(onViewInPayments) },
                enabled = paymentId != null,
                modifier = Modifier
                    .size(48.dp)
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(12.dp),
                    ),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ReceiptLong,
                    contentDescription = "Ver en Pagos",
                    tint = if (paymentId != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                    },
                )
            }
        }

        // ── F-1: modest "done" affirmation (green), Queued-only ───────
        // Queued deliberately skips the confetti (PaymentApprovedScreen) — without this,
        // the screen has NO green anywhere and the amber pending-sync banner below becomes
        // the ONLY colored element, so a cashier scanning for a verdict sees one signal and
        // it's a warning. This is the "verde" half of the brief's "verde/ámbar" — modest on
        // purpose (icon + one line), not the full celebration. Text is onSurface, not
        // statusSuccess: full-strength green (#10B981) as body text on a light background is
        // itself only ≈2.5:1 (same class of bug as the amber-text fix above) — color carries
        // the icon, weight carries the text.
        if (pendingSyncMessage != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 12.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.avoqadoColors.statusSuccess,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Cobro aprobado",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // 🧾 La nota. Antes estos elementos iban sueltos uno tras otro y se acababan a
        // media pantalla: sin borde inferior el ojo no sabia donde terminaba la nota, y el
        // hueco de abajo se leia como algo faltante. El ticket cierra el bloque.
        // Mismo asset y mismo encimado del QR que el riel Blumon (PaymentScreen).
        Spacer(modifier = Modifier.weight(1f))

        // Una dirección vacía no es dirección (misma regla que el ticket, QrDelRecibo): el
        // servidor puede contestar sin recibo y la recuperación por S5/S6 lo deja en "".
        val qrUrl = state.receipt?.receiptUrl?.takeIf { showReceiptScreen && QrDelRecibo.debeIntentarse(it) }
        Box(modifier = Modifier.fillMaxWidth()) {
            ReceiptTicketBackground(
                modifier = Modifier.matchParentSize(),
                // El QR mide 160dp: la mitad sobresale del borde de arriba. Sin QR (venta sin internet) no hay a qué hacerle lugar.
                topOverlap = if (isSerializedFlow || pregunta != null || qrUrl == null) 16.dp else 80.dp,
                deCabeza = !isSerializedFlow && pregunta == null && qrUrl == null,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // ── QR Code Receipt (normal) OR proof-of-sale photo (serialized SIM sale) ──
                if (!isSerializedFlow) {
                    if (pregunta != null) {
                        Spacer(modifier = Modifier.height(28.dp))
                        pregunta(qrUrl)
                        Spacer(modifier = Modifier.height(12.dp))
                    } else if (qrUrl != null) {
                        Box(
                            modifier = Modifier
                                .size(160.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color.White)
                                .border(
                                    width = 8.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                    shape = RoundedCornerShape(24.dp),
                                ),
                        ) {
                            Image(
                                painter = rememberQrBitmapPainter(
                                    content = qrUrl,
                                    size = 120.dp,
                                    padding = 0.dp,
                                ),
                                contentDescription = "Código QR del ticket",
                                modifier = Modifier
                                    .size(120.dp)
                                    .align(Alignment.Center),
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "Escanea el código QR para descargar el ticket",
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                        )

                        Spacer(modifier = Modifier.height(16.dp))
                    } else {
                        Spacer(modifier = Modifier.height(36.dp))
                    }
                } else if (canTakeProofOfSalePhoto) {
                    com.jaac.avoqado_tpv.features.payment.presentation.components.ProofOfSalePhotoSection(
                        isPortabilidad = isPortabilidad,
                        lineaPhotoPath = lineaPhotoPath,
                        portabilidadPhotoPath = portabilidadPhotoPath,
                        isUploading = isUploadingProofOfSale,
                        isComplete = proofOfSaleComplete,
                        onTapLinea = {
                            if (lineaPhotoPath != null) {
                                viewingPhotoLabel = ProofSlot.VINCULACION
                            } else {
                                currentPhotoLabel = ProofSlot.VINCULACION
                                showProofOfSaleCamera = true
                            }
                        },
                        onTapPortabilidad = {
                            if (portabilidadPhotoPath != null) {
                                viewingPhotoLabel = ProofSlot.PORTABILIDAD
                            } else {
                                currentPhotoLabel = ProofSlot.PORTABILIDAD
                                showProofOfSaleCamera = true
                            }
                        },
                    )

                    Spacer(modifier = Modifier.height(16.dp))
                }
                if (isSerializedFlow && proofOfSaleMessage != null) {
                    Text(
                        text = proofOfSaleMessage,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }

                // ── Cash indicator ───────────────────────────────────────────
                if (state.isCash) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.tertiaryContainer)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.AttachMoney,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Pago en efectivo",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }

                // Perforacion: es lo que convierte el bloque en "nota que se corta".
                // El flujo serializado la omite — ahi arriba va la foto, no el QR (igual que Blumon).
                if (!isSerializedFlow) {
                    ReceiptPerforation()
                    Spacer(modifier = Modifier.height(if (pregunta != null) 8.dp else 20.dp))
                }

                // ── Total pagado ─────────────────────────────────────────────
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Total pagado",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "$${String.format(Locale.US, "%,.2f", totalAmount)}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Medido en la N86: `outlineVariant` es #2A2A2A, EXACTAMENTE el mismo valor que
                // `surface` — sobre el ticket aclarado se leia como una raya NEGRA. Igual que
                // el tinte del ticket, el token asumia otro fondo. onSurface a alfa bajo se
                // separa hacia el lado correcto en ambos temas.
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))

                Spacer(modifier = Modifier.height(8.dp))

                // ── Breakdown: Monto ─────────────────────────────────────────
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Monto",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "$${String.format(Locale.US, "%,.2f", subtotalAmount)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // ── Breakdown: Propina ───────────────────────────────────────
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Propina",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "$${String.format(Locale.US, "%,.2f", tipAmount)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // ── Reference ────────────────────────────────────────────────
                if (state.referenceNumber != null && !state.isCash) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Ref: ${state.referenceNumber}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // ── F-1: pending-sync note (amber, NOT red) ───────────────────
                // The charge succeeded; only Avoqado's record of it is still queued. Same icon
                // language as the "pending payments" device alert (statusWarning + Icons.Default.Sync)
                // so the cashier reads it as "handled itself", not "broken" — but the TEXT is
                // onSurface, not statusWarning. Fix round 1: amber-on-amber-tint text was ≈1.96:1 in
                // light theme (WCAG AA body text needs 4.5:1) — on a handheld under store lighting
                // that made the exact "don't recharge" sentence the least readable text on screen.
                // onSurface on the same tinted background lands at ≈16:1 in light theme, matching
                // every other text element in this composable (Total pagado / Monto / Propina all
                // use onSurface already). DeviceAlertBanner's statusWarning precedent uses it as a
                // SOLID fill with white text, not as a same-hue tint+text pairing — doesn't apply here.
                if (pendingSyncMessage != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                (if (registroConfirmado) MaterialTheme.avoqadoColors.statusSuccess
                                else MaterialTheme.avoqadoColors.statusWarning).copy(alpha = 0.12f),
                            )
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (registroConfirmado) Icons.Default.CheckCircle else Icons.Default.Sync,
                            contentDescription = null,
                            tint = if (registroConfirmado) MaterialTheme.avoqadoColors.statusSuccess
                            else MaterialTheme.avoqadoColors.statusWarning,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = pendingSyncMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                // Aire entre los totales y el borde de abajo del ticket.
                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        // El ticket se mide por su contenido A PROPOSITO: el vector trae las muescas al
        // 58% de su alto (213.5/368) y con FillBounds estirarlo las desalinea del
        // punteado. Asi que la holgura se reparte AFUERA, con un weight a cada lado —
        // medido en la N86 quedaban 380px muertos arriba contra 20px abajo.
        Spacer(modifier = Modifier.weight(1f))


        // ── Receipt actions (Print optional per device) ──────────────
        if (paymentId != null || (state.isCash && !state.orderItems.isNullOrEmpty() && showPrintButton)) {
            val buttonShape = RoundedCornerShape(12.dp)
            val dividerColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(buttonShape)
                    .border(
                        width = 1.dp,
                        color = dividerColor,
                        shape = buttonShape,
                    ),
            ) {
                if (showPrintButton) {
                    // 🖨️ Print button
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(receiptChromeFill())
                            .clickable(enabled = !isPrinting) { onPrintReceipt() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            if (isPrinting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Print,
                                    contentDescription = "Imprimir",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (isPrinting) "Imprimiendo…" else "Imprimir",
                                maxLines = 1, // si algún día no cabe, se corta: no se parte en dos renglones
                                overflow = TextOverflow.Ellipsis,
                                style = letraDeLosBotonesDelTicket(),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    if (paymentId != null) {
                        // Divider
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(dividerColor),
                        )
                    }
                }

                if (paymentId != null) {
                    // 📧 Email button
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(receiptChromeFill())
                            .clickable(enabled = !isSendingReceipt) { showEmailDialog = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            val enviando = isSendingReceipt && !porWhatsApp
                            if (enviando) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Email,
                                    contentDescription = "Email",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (enviando) "Enviando…" else "Email",
                                style = letraDeLosBotonesDelTicket(),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    // Divider
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(dividerColor),
                    )

                    // 💬 WhatsApp button
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(receiptChromeFill())
                            .clickable(enabled = !isSendingReceipt) { showWhatsAppDialog = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            val enviando = isSendingReceipt && porWhatsApp
                            if (enviando) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            } else {
                                Text(
                                    text = "WA",
                                    style = letraDeLosBotonesDelTicket(),
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF25D366),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (enviando) "Enviando…" else "WhatsApp",
                                style = letraDeLosBotonesDelTicket(),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    // ── Email dialog (simple inline for AngelPay — no customer search) ──
    if (showEmailDialog) {
        AngelPayEmailDialog(
            onDismiss = { showEmailDialog = false },
            onSend = { email ->
                porWhatsApp = false
                onSendReceiptEmail(email)
                showEmailDialog = false
            },
            isLoading = isSendingReceipt,
        )
    }

    // 💬 WhatsApp dialog
    if (showWhatsAppDialog) {
        WhatsAppReceiptDialog(
            onDismiss = { showWhatsAppDialog = false },
            onSend = { phone, _ ->
                porWhatsApp = true
                phone?.let(onSendReceiptWhatsApp) // la Nexgo no busca clientes: siempre va escrito
                showWhatsAppDialog = false
            },
            isLoading = isSendingReceipt,
            showCustomerSearch = false, // sin buscador detrás, el campo no encontraba a nadie (hz:20bf198f:D4)
        )
    }

    // 📸 Proof-of-sale camera dialog (full screen) — serialized SIM sale only.
    // Mirrors Blumon's own post-payment "Vinculación" camera wiring exactly.
    if (showProofOfSaleCamera) {
        val context = androidx.compose.ui.platform.LocalContext.current
        val outputDirectory = remember {
            val dir = java.io.File(context.cacheDir, "proof_of_sale_photos")
            dir.mkdirs()
            dir
        }
        val cameraLabel = when (currentPhotoLabel) {
            ProofSlot.VINCULACION -> "1. Vinculación"
            ProofSlot.PORTABILIDAD -> "2. Portabilidad"
        }

        com.jaac.avoqado_tpv.features.verification.presentation.components.CameraPreviewScreen(
            onPhotoCaptured = { photoPath ->
                showProofOfSaleCamera = false
                capturedPhotoPath = photoPath
            },
            onClose = { showProofOfSaleCamera = false },
            outputDirectory = outputDirectory,
            photoLabel = cameraLabel,
        )
    }

    // 📸 Photo preview dialog with confirm/retake (multi-photo wizard for portabilidad)
    capturedPhotoPath?.let { photoPath ->
        val numberKind = currentPhotoLabel.numberKind
        com.jaac.avoqado_tpv.features.payment.presentation.components.ProofOfSalePhotoPreviewDialog(
            photoPath = photoPath,
            numberLabel = numberKind.label.takeIf { linkingNumberEnabled },
            initialNumber = numberDrafts.initial(currentPhotoLabel.name, proofNumber(currentPhotoLabel)),
            numberKind = numberKind,
            verificationId = proofVerificationId,
            numberCapture = numberCapture,
            onNumberChange = { numberDrafts.update(currentPhotoLabel.name, it) },
            onConfirm = { number ->
                numberDrafts.clear(currentPhotoLabel.name)
                if (currentPhotoLabel == ProofSlot.VINCULACION) {
                    lineaPhotoPath = photoPath
                } else {
                    portabilidadPhotoPath = photoPath
                }
                onProofOfSalePhotoTaken(photoPath, currentPhotoLabel, number)
                capturedPhotoPath = null

                if (isPortabilidad) {
                    when {
                        currentPhotoLabel == ProofSlot.VINCULACION && portabilidadPhotoPath == null -> {
                            currentPhotoLabel = ProofSlot.PORTABILIDAD
                            showProofOfSaleCamera = true
                        }
                        currentPhotoLabel == ProofSlot.PORTABILIDAD && lineaPhotoPath == null -> {
                            currentPhotoLabel = ProofSlot.VINCULACION
                            showProofOfSaleCamera = true
                        }
                    }
                }
            },
            onRetake = {
                capturedPhotoPath = null
                showProofOfSaleCamera = true
            },
            onDismiss = { capturedPhotoPath = null },
        )
    }

    // 📸 View existing photo with retake option
    viewingPhotoLabel?.let { label ->
        val viewingPath = if (label == ProofSlot.VINCULACION) lineaPhotoPath else portabilidadPhotoPath
        viewingPath?.let { path ->
            com.jaac.avoqado_tpv.features.payment.presentation.components.ProofOfSalePhotoPreviewDialog(
                photoPath = path,
                onConfirm = { viewingPhotoLabel = null },
                onRetake = {
                    viewingPhotoLabel = null
                    onRetakeProofOfSalePhoto(label)
                    if (label == ProofSlot.VINCULACION) lineaPhotoPath = null else portabilidadPhotoPath = null
                    currentPhotoLabel = label
                    showProofOfSaleCamera = true
                },
                onDismiss = { viewingPhotoLabel = null },
                confirmText = "Cerrar",
                retakeText = "Retomar",
            )
        }
    }
}

/**
 * Simple email dialog for AngelPay (no customer search).
 */
@Composable
private fun AngelPayEmailDialog(
    onDismiss: () -> Unit,
    onSend: (String) -> Unit,
    isLoading: Boolean,
) {
    var email by remember { mutableStateOf("") }
    val isValid = email.contains("@") && email.contains(".")

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Card(
            modifier = Modifier.fillMaxWidth(0.9f),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Default.Email,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp),
                )
                Text(
                    text = "Enviar ticket",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Correo electrónico") },
                    placeholder = { Text("ejemplo@correo.com") },
                    singleLine = true,
                    enabled = !isLoading,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Email,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                    ),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                ) {
                    androidx.compose.material3.TextButton(onClick = onDismiss, enabled = !isLoading) {
                        Text("Cancelar")
                    }
                    Button(onClick = { onSend(email.trim()) }, enabled = isValid && !isLoading) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (isLoading) "Enviando..." else "Enviar")
                    }
                }
            }
        }
    }
}

// ── Previews ─────────────────────────────────────────────────────────

@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPaySuccessWithQrPreview() {
    AvoqadoTheme {
        AngelPaySuccessContent(
            state = AngelPayPaymentState.Success(
                authCode = "502511",
                amount = "150.00",
                tipAmount = "15.00",
                receipt = PaymentReceipt(
                    paymentId = "test123",
                    receiptUrl = "https://api.avoqado.io/api/v1/public/receipt/test",
                    accessKey = "test",
                    amount = BigDecimal("150.00"),
                    tipAmount = BigDecimal("15.00"),
                ),
                referenceNumber = "REF123456",
            ),
            showReceiptScreen = true,
            onPrintReceipt = {},
            onNavigateHome = {},
            onStartNewPayment = {},
        )
    }
}

@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPaySuccessCashPreview() {
    AvoqadoTheme {
        AngelPaySuccessContent(
            state = AngelPayPaymentState.Success(
                authCode = "EFECTIVO",
                amount = "200.00",
                tipAmount = null,
                isCash = true,
                referenceNumber = "CASH-1710000000000",
            ),
            showReceiptScreen = false,
            onPrintReceipt = {},
            onNavigateHome = {},
            onStartNewPayment = {},
        )
    }
}

@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPaySuccessPendingSyncPreview() {
    // F-1: card charged, backend record still queued — success chrome, green "Cobro
    // aprobado" affirmation, amber note, NOT the red ErrorContent. Dark theme (default).
    AvoqadoTheme(darkTheme = true) {
        AngelPaySuccessContent(
            state = AngelPayPaymentState.Success(
                authCode = "AUTH77",
                amount = "150.00",
                tipAmount = "15.00",
                referenceNumber = "195978383755",
            ),
            showReceiptScreen = false,
            onPrintReceipt = {},
            pendingSyncMessage = "El pago con tarjeta fue procesado, pero Avoqado no respondió. " +
                "El registro quedó EN COLA y se completará automáticamente al recuperar conexión. " +
                "NO vuelvas a cobrar.",
            onNavigateHome = {},
            onStartNewPayment = {},
        )
    }
}

@Preview(device = PAX_A910S, showSystemUi = true)
@Composable
private fun AngelPaySuccessPendingSyncLightPreview() {
    // Fix round 1: the dark-theme-only preview above structurally could not catch the
    // amber-text-on-amber-tint contrast failure (≈1.96:1) — AvoqadoTheme{} defaults to
    // dark. This is the light-theme twin so the fix (onSurface text, ≈16:1) is checkable
    // in the Android Studio preview pane without a light-mode device.
    AvoqadoTheme(darkTheme = false) {
        AngelPaySuccessContent(
            state = AngelPayPaymentState.Success(
                authCode = "AUTH77",
                amount = "150.00",
                tipAmount = "15.00",
                referenceNumber = "195978383755",
            ),
            showReceiptScreen = false,
            onPrintReceipt = {},
            pendingSyncMessage = "El pago con tarjeta fue procesado, pero Avoqado no respondió. " +
                "El registro quedó EN COLA y se completará automáticamente al recuperar conexión. " +
                "NO vuelvas a cobrar.",
            onNavigateHome = {},
            onStartNewPayment = {},
        )
    }
}
