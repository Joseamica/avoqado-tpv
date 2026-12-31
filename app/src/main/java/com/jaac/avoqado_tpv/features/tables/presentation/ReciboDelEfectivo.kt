package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoSecondaryButton
import com.jaac.avoqado_tpv.core.presentation.components.rememberQrBitmapPainter
import com.jaac.avoqado_tpv.core.presentation.systemui.ImmersiveSystemUiEffect
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.core.printer.QrDelRecibo
import com.jaac.avoqado_tpv.features.payment.data.ImpresoraDelCobroEnEfectivo
import com.jaac.avoqado_tpv.features.payment.data.TicketDeEfectivo
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.nombre
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject

/** Cómo va el papel del recibo que está en pantalla. */
data class EstadoDelPapel(
    /** «Opciones de ticket» de Configuración («Mostrar QR y botón de imprimir»): apagado, ni QR ni papel, igual que al cobrar con tarjeta. */
    val conTicket: Boolean = true,
    val hayImpresora: Boolean = false,
    val imprimiendo: Boolean = false,
    /** «Ticket impreso» o por qué no salió. */
    val aviso: String? = null,
    val fallo: Boolean = false,
)

/** hz:9a3fa1e1:D4 (22-dic): imprime el ticket del efectivo. Va aparte de [TableCheckoutViewModel]: el papel no toca el dinero. */
@HiltViewModel
class ReciboDelEfectivoViewModel @Inject constructor(
    private val impresora: ImpresoraDelCobroEnEfectivo,
    private val ajustes: TpvSettingsRepository,
) : ViewModel() {

    private val _papel = MutableStateFlow(EstadoDelPapel())
    val papel: StateFlow<EstadoDelPapel> = _papel.asStateFlow()

    /** Cuál recibo está en pantalla: con un papel que tarda, «Listo» y otro cobro llegan antes de que acabe de salir. */
    private var recibo = 0

    init {
        viewModelScope.launch {
            val hay = impresora.hayImpresora()
            _papel.update { it.copy(hayImpresora = hay) }
        }
    }

    /** Otro cobro de la misma cuenta: su recibo no arrastra el «Ticket impreso» del anterior. */
    fun empezar() {
        recibo++
        _papel.update { it.copy(conTicket = ajustes.getCurrentSettings().showReceiptScreen, aviso = null, fallo = false) }
    }

    fun imprimir(receipt: CashReceiptSummary) {
        if (_papel.value.imprimiendo) return
        val deEste = recibo
        _papel.update { it.copy(imprimiendo = true, aviso = null, fallo = false) }
        viewModelScope.launch {
            val resultado = impresora.imprimir(ticketDelEfectivo(receipt))
            _papel.update {
                if (recibo != deEste) return@update it.copy(imprimiendo = false)
                it.copy(
                    imprimiendo = false,
                    aviso = resultado.fold({ "Ticket impreso" }, { e -> e.message?.takeIf(String::isNotBlank) ?: "No se pudo imprimir el ticket" }),
                    fallo = resultado.isFailure,
                )
            }
        }
    }
}

/**
 * El papel de [receipt]. Los productos, descuentos y cargos sólo salen si el cobro pagó la cuenta ENTERA: en un abono, el papel diría que
 * esos productos costaron lo que pagó una persona. El detalle completo va en el ticket digital (el QR).
 */
internal fun ticketDelEfectivo(receipt: CashReceiptSummary): TicketDeEfectivo {
    val cuenta = receipt.cuenta?.takeIf {
        it.paidAmount.signum() == 0 && receipt.amount.compareTo(it.tarjeta?.total ?: it.total) == 0
    }
    return TicketDeEfectivo(
        total = receipt.totalAmount,
        propina = receipt.tipAmount,
        folio = receipt.orderNumber,
        url = receipt.receiptUrl,
        autofactura = receipt.autofacturaAvailable,
        sinConexion = receipt.queued,
        renglones = cuenta?.items.orEmpty().map { item ->
            TicketDeEfectivo.Renglon(
                cantidad = item.quantity,
                nombre = item.productName ?: "Producto",
                importe = item.total,
                extras = item.modifiers.map { TicketDeEfectivo.Extra(it.name, it.price) },
                nota = item.notes,
                cortesia = item.isCortesia,
                kilos = item.weightQuantity,
                precioPorKilo = item.unitPrice,
            )
        },
        descuentos = cuenta?.descuentosDelPapel().orEmpty(),
        cargo = (cuenta?.cargoDelPapel() ?: BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP),
    )
}

/** Con la tarjeta del SERVIDOR, lo que cada descuento de verdad rebajó; sin ella, los renglones de siempre. Los del mismo nombre, en uno. */
private fun OrderDetail.descuentosDelPapel(): List<DescuentoConNombre> {
    val delServidor = tarjeta?.renglones?.filter { it.tipo == "DESCUENTO" }?.map { DescuentoConNombre(it.etiqueta, -it.importe) }
    val todos = delServidor
        ?: orderDiscounts.map { DescuentoConNombre(it.name.ifBlank { "Descuento" }, it.amount) }.ifEmpty {
            listOf(DescuentoConNombre("Descuento", discountAmount)).filter { it.monto.signum() > 0 }
        }
    return todos.groupBy { it.nombre }.map { (nombre, iguales) -> DescuentoConNombre(nombre, iguales.map { it.monto }.reduce(BigDecimal::add)) }
}

private fun OrderDetail.cargoDelPapel(): BigDecimal =
    tarjeta?.renglones?.filter { it.tipo == "CARGO" }?.fold(BigDecimal.ZERO) { suma, r -> suma + r.importe } ?: serviceChargeAmount

/** hz:f0b1dac7:D1: un cierre en $0.00 (cuenta regalada) no es un «cobro». */
internal fun tituloDelRecibo(receipt: CashReceiptSummary): String {
    val cierre = receipt.totalAmount.signum() == 0
    return when {
        cierre -> "Cuenta cerrada"
        receipt.queued -> "Cobro guardado"
        else -> "Cobro registrado"
    }
}

/**
 * El recibo de un cobro en EFECTIVO: cuánto se cobró, el cambio, el QR del ticket e «Imprimir ticket». Sale en TODO cobro (también en un
 * abono o sin internet). [falta] = lo que la cuenta todavía debe después de este cobro.
 *
 * El cliente califica la visita desde su ticket digital (el QR); aquí no se pide, para no juntar una reseña por cada parte de la cuenta.
 */
@Composable
internal fun CashReceiptDialog(
    receipt: CashReceiptSummary,
    falta: BigDecimal,
    onDismiss: () -> Unit,
    viewModel: ReciboDelEfectivoViewModel,
) {
    val papel by viewModel.papel.collectAsStateWithLifecycle()
    LaunchedEffect(receipt) { viewModel.empezar() }
    ReciboDelEfectivo(receipt, falta, papel, onImprimir = { viewModel.imprimir(receipt) }, onListo = onDismiss)
}

@Composable
internal fun ReciboDelEfectivo(
    receipt: CashReceiptSummary,
    falta: BigDecimal,
    papel: EstadoDelPapel,
    onImprimir: () -> Unit,
    onListo: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onListo,
        modifier = Modifier.sinDobleToque(),
        // Como las hojas: sobre el gris de fábrica de una ventana, el contorno de «Listo» no se ve.
        containerColor = MaterialTheme.colorScheme.surface,
        // Aquí se lee el cambio que hay que entregar: un toque afuera no lo borra.
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.avoqadoColors.statusSuccess) },
        title = {
            ImmersiveSystemUiEffect()
            Text(tituloDelRecibo(receipt), textAlign = TextAlign.Center)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
            ) {
                Text(
                    text = pesos(receipt.totalAmount),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (receipt.tipAmount.signum() > 0) Renglon("Con ${pesos(receipt.tipAmount)} de propina")
                recibidoYCambio(receipt)?.let { (recibio, cambio) ->
                    Renglon(recibio)
                    Text(
                        text = cambio,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
                if (falta.signum() > 0) Renglon("Falta cobrar ${pesos(falta)}")
                val url = receipt.receiptUrl?.takeIf { QrDelRecibo.debeIntentarse(it) }
                when {
                    receipt.queued -> Renglon("Sin conexión: se guardó en la terminal y se sube solo.")
                    url != null && papel.conTicket -> {
                        // Fondo blanco con margen también en el tema oscuro: sin él, la cámara no lee el código.
                        Box(Modifier.background(Color.White, RoundedCornerShape(12.dp)).padding(Spacing.Space3)) {
                            Image(
                                painter = rememberQrBitmapPainter(content = url, size = 120.dp),
                                contentDescription = "Código QR del ticket",
                                modifier = Modifier.size(120.dp),
                            )
                        }
                        Renglon(QrDelRecibo.leyenda(receipt.autofacturaAvailable).trim())
                    }
                }
                papel.aviso?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (papel.fallo) MaterialTheme.colorScheme.error else MaterialTheme.avoqadoColors.statusSuccess,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
                if (papel.hayImpresora && papel.conTicket) {
                    AvoqadoButton(
                        text = if (papel.imprimiendo) "Imprimiendo…" else "Imprimir ticket",
                        onClick = onImprimir,
                        enabled = !papel.imprimiendo,
                        icon = Icons.Default.Print,
                        fullWidth = true,
                    )
                    AvoqadoSecondaryButton(text = "Listo", onClick = onListo, fullWidth = true)
                } else {
                    AvoqadoButton(text = "Listo", onClick = onListo, fullWidth = true)
                }
            }
        },
    )
}

@Composable
private fun Renglon(texto: String) = Text(
    text = texto,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
)

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360x640 — efectivo con cambio, propina y QR")
@Composable
private fun ReciboDelEfectivoPreview() {
    AvoqadoTheme {
        ReciboDelEfectivo(
            receipt = CashReceiptSummary(
                amount = BigDecimal("250.00"),
                tipAmount = BigDecimal("12.50"),
                totalAmount = BigDecimal("262.50"),
                orderNumber = "ORD-1700000000193",
                receiptUrl = "https://example.com/receipts/public/demo",
                autofacturaAvailable = true,
                queued = false,
                isSettlingPayment = false,
                recibido = BigDecimal("300.00"),
            ),
            falta = BigDecimal("250.00"),
            papel = EstadoDelPapel(hayImpresora = true),
            onImprimir = {},
            onListo = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360x640 — efectivo sin internet y sin papel")
@Composable
private fun ReciboDelEfectivoSinInternetPreview() {
    AvoqadoTheme {
        ReciboDelEfectivo(
            receipt = CashReceiptSummary(
                amount = BigDecimal("220.00"),
                tipAmount = BigDecimal.ZERO,
                totalAmount = BigDecimal("220.00"),
                orderNumber = null,
                receiptUrl = null,
                autofacturaAvailable = false,
                queued = true,
                isSettlingPayment = true,
            ),
            falta = BigDecimal.ZERO,
            papel = EstadoDelPapel(hayImpresora = true, aviso = "La impresora no tiene papel", fallo = true),
            onImprimir = {},
            onListo = {},
        )
    }
}
