package com.jaac.avoqado_tpv.features.payment.data.processor.angelpay

import com.jaac.avoqado_tpv.features.payment.domain.model.OrderNumberFormatter
import com.angelpay.angelpaysdk.models.PrintAlignmentRequest
import com.angelpay.angelpaysdk.models.PrintFontSizeRequest
import com.angelpay.angelpaysdk.models.PrintStyleRequest
import com.angelpay.angelpaysdk.models.PrintTicketItemRequest
import com.angelpay.angelpaysdk.models.PrintTicketItemType
import com.angelpay.angelpaysdk.models.PrintTicketRequest
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.jaac.avoqado_tpv.core.printer.ImpresoraAngelPay
import com.jaac.avoqado_tpv.core.printer.LeyendaIva
import com.jaac.avoqado_tpv.core.printer.TextoDelPie
import com.jaac.avoqado_tpv.core.printer.TextosDelPie
import com.jaac.avoqado_tpv.core.printer.TotalesDelCobro
import com.jaac.avoqado_tpv.features.payment.domain.processor.UnifiedTransaction
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

/**
 * Single source of truth for building [PrintTicketRequest] payloads sent
 * to `AngelPaySDK.printTicket(...)` (manual SDK 1.0.8 §12).
 *
 * Both code paths that need to print a ticket from a Nexgo terminal call
 * into this builder:
 * - [com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayPaymentViewModel.printReceipt]
 *   — prints the receipt of a payment that just completed, from the
 *   AngelPay success screen. Has rich context (venue, staff, order, tip).
 * - [AngelPaySdkPostOperationsAdapter.printTicket] — prints a ticket
 *   from the SuperAdmin "Reconciliación con el Procesador" lookup, where
 *   the only data available is a [UnifiedTransaction] returned by the
 *   SDK's transaction history.
 *
 * Keeping the layout in one place avoids the classic copy-paste drift
 * where the ticket header reads "AVOQADO TPV" from one entry point and
 * something different from the other after a UX tweak.
 */
@Singleton
class AngelPayTicketBuilder @Inject constructor() {

    /**
     * Build the ticket printed right after a successful AngelPay payment
     * (called from the success screen's print button on Nexgo terminals
     * that have a built-in thermal printer — e.g. N86).
     *
     * @param amount Base amount in pesos (without tip).
     * @param tipAmount Tip portion in pesos. Pass [BigDecimal.ZERO] when
     *   there is no tip — that row is hidden automatically.
     * @param authCode SDK-issued authorization code from the [com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayPaymentState.Success] state.
     * @param referenceNumber SDK-issued reference for this transaction.
     * @param venueName Display name of the merchant's venue (header).
     * @param staffName Operator who processed the payment (audit row).
     * @param orderNumber Order/fast-payment reference, null for one-off
     *   fast payments without an order.
     */
    fun buildPaymentTicket(
        amount: BigDecimal,
        tipAmount: BigDecimal,
        authCode: String,
        referenceNumber: String?,
        venueName: String?,
        venueLegalName: String? = null,
        venueRfc: String? = null,
        venueRegimenFiscal: String? = null, // hz:41d22374:D3: debajo del RFC
        venueAddress: String? = null,
        venueCity: String? = null,
        venueState: String? = null,
        venueZipCode: String? = null,
        venueTimeZone: TimeZone = TimeZone.getTimeZone(com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO),
        staffName: String?,
        orderNumber: String?,
        receiptUrl: String? = null,
        appVersionName: String? = null,
        cardBrand: String? = null,
        maskedPan: String? = null,
        entryMode: String? = null,
        autofacturaAvailable: Boolean = false,
        orderItems: List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>? = null,
        discountAmount: BigDecimal = BigDecimal.ZERO,
        serviceChargeAmount: BigDecimal = BigDecimal.ZERO,
        paymentMethod: String? = null,
        isCash: Boolean = false,
        ventaGuardadaSinConexion: Boolean = false,
        // hz:41d22374:D2: los bloques «Texto» del Diseño del ticket (`SecureStorage.textosDelPie`); null = nunca bajaron.
        textosDelPie: List<TextoDelPie>? = null,
        // hz:eee2741e:D3: los nombres que suman `discountAmount`; null o si no cuadran = «Descuento» como siempre.
        descuentos: List<com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre>? = null,
    ): PrintTicketRequest {
        val centerBold = PrintStyleRequest(
            alignment = PrintAlignmentRequest.CENTER,
            isBold = true,
            fontSize = PrintFontSizeRequest.LARGE,
        )
        val centerNormalBold = PrintStyleRequest(
            alignment = PrintAlignmentRequest.CENTER,
            isBold = true,
        )
        val centerNormal = PrintStyleRequest(alignment = PrintAlignmentRequest.CENTER)
        val centerSmall = PrintStyleRequest(
            alignment = PrintAlignmentRequest.CENTER,
            fontSize = PrintFontSizeRequest.SMALL,
        )
        val normal = PrintStyleRequest()
        val totalStyle = PrintStyleRequest(isBold = true, fontSize = PrintFontSizeRequest.LARGE)

        val total = amount + tipAmount
        val papel = com.jaac.avoqado_tpv.core.printer.TotalesDelCobro.desdeLoCobrado(
            total = total, propina = tipAmount, descuento = discountAmount,
            renglones = orderItems.orEmpty().map { it.totalPrice }, cargo = serviceChargeAmount,
        )

        // Current date/time in venue timezone (matches PAX printReceipt).
        val dateFormat = SimpleDateFormat("dd/MM/yyyy", Locale("es", "MX"))
            .apply { timeZone = venueTimeZone }
        val timeFormat = SimpleDateFormat("HH:mm:ss", Locale("es", "MX"))
            .apply { timeZone = venueTimeZone }
        val now = Date()

        val header = buildList {
            // ── Venue identity (header) ────────────────────────────────
            add(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TEXT,
                    text = venueName?.takeIf { it.isNotBlank() } ?: "AVOQADO TPV",
                    style = centerBold,
                )
            )
            if (!venueLegalName.isNullOrBlank() && venueLegalName != venueName) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TEXT,
                        text = venueLegalName,
                        style = centerNormalBold,
                    )
                )
            }
            if (!venueRfc.isNullOrBlank()) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TEXT,
                        text = "RFC: $venueRfc",
                        style = centerNormal,
                    )
                )
            }
            // hz:41d22374:D3 (CFF 29-A fr. I): partido POR PALABRAS al ancho de la Nexgo. Un PARAGRAPH no sirve: el SDK lo
            // corta cada 32 letras, a media palabra («Simplificad» / «o de Confianza»; Codex D3 r1 #3).
            if (!venueRegimenFiscal.isNullOrBlank()) {
                TextosDelPie.partirPorPalabras("Régimen: $venueRegimenFiscal", TextosDelPie.ANCHO_NEXGO).forEach { renglon ->
                    add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = renglon, style = centerNormal))
                }
            }
            val addressLine = buildAddressLine(venueAddress, venueCity, venueState, venueZipCode)
            if (!addressLine.isNullOrBlank()) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.PARAGRAPH,
                        text = addressLine,
                        style = centerSmall,
                    )
                )
            }
            add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))
        }

        val body = buildList {
            if (ventaGuardadaSinConexion) {
                add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = "Venta guardada sin conexión", style = centerNormalBold))
            }
            // ── Folio + Fecha + Cajero (sale identifiers) ──────────────
            if (!orderNumber.isNullOrBlank()) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TWO_COLUMNS,
                        left = "FOLIO",
                        right = OrderNumberFormatter.display(orderNumber) ?: orderNumber, // hz:5aca39b0:D2: el folio de la pantalla
                        style = normal,
                    )
                )
            }
            add(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TWO_COLUMNS,
                    left = "FECHA",
                    right = "${dateFormat.format(now)} ${timeFormat.format(now)}",
                    style = normal,
                )
            )
            if (!staffName.isNullOrBlank()) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TWO_COLUMNS,
                        left = "CAJERO",
                        right = staffName,
                        style = normal,
                    )
                )
            }
            add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))

            // Sólo el remoto aporta artículos; los callers locales conservan los defaults.
            orderItems.orEmpty().forEach { item ->
                dosColumnas("${item.quantity} x ${item.productName}", "${formatMoney(item.totalPrice)} MXN", normal)
                item.kilosDelPapel?.let { add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = "  $it", style = normal)) }
                item.modifiers.forEach { modifier ->
                    add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = "  ${modifier.name}", style = normal))
                }
                item.notes?.takeIf { it.isNotBlank() }?.let { note ->
                    TextosDelPie.partirComoVino(note, TextosDelPie.ANCHO_NEXGO).forEach {
                        add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = it, style = normal))
                    }
                }
            }
            // Un solo cálculo para PAX/Nexgo: bruto - descuento + cargo + propina = cobrado.
            add(PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS,
                left = "Subtotal", right = "${formatMoney(papel.subtotal)} MXN", style = normal))
            TotalesDelCobro.descuentosDelPapel(papel, descuentos).forEach { d -> dosColumnas(d.nombre, "-${formatMoney(d.monto)} MXN", normal) }
            if (papel.cargo > BigDecimal.ZERO) {
                add(PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS,
                    left = "Cargo", right = "${formatMoney(papel.cargo)} MXN", style = normal))
            }
            add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = LeyendaIva.TEXTO, style = normal))
            if (tipAmount > BigDecimal.ZERO) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TWO_COLUMNS,
                        left = "Propina",
                        right = "${formatMoney(tipAmount)} MXN",
                        style = normal,
                    )
                )
            }
            add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))
            add(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TWO_COLUMNS,
                    left = "TOTAL",
                    right = "${formatMoney(total)} MXN",
                    style = totalStyle,
                )
            )
            add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))

            // ── Payment method + auth/reference ────────────────────────
            val paymentMethodText = if (isCash) "EFECTIVO" else paymentMethod?.takeIf { it.isNotBlank() } ?: buildPaymentMethodText(cardBrand, maskedPan, entryMode)
            add(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TEXT,
                    text = "Forma de pago: $paymentMethodText",
                    style = normal,
                )
            )
            if (!isCash) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TWO_COLUMNS,
                        left = "Autorización",
                        right = authCode.ifBlank { "-" },
                        style = normal,
                    )
                )
                if (!referenceNumber.isNullOrBlank()) {
                    add(
                        PrintTicketItemRequest(
                            type = PrintTicketItemType.TWO_COLUMNS,
                            left = "Referencia",
                            right = referenceNumber,
                            style = normal,
                        )
                    )
                }
            }
        }

        val footer = buildList {
            // ── Fiscal disclaimer (Mexican requirement) ────────────────
            add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))
            add(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TEXT,
                    text = "ESTE NO ES UN COMPROBANTE",
                    style = centerNormalBold,
                )
            )
            add(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TEXT,
                    text = "FISCAL",
                    style = centerNormalBold,
                )
            )

            // ── Receipt URL (QR code via IMAGE_BASE64) ─────────────────
            // The SDK 1.0.8 supports IMAGE_BASE64 / IMAGE_URI item types
            // (confirmed by inspecting com.angelpay.angelpaysdk.models.
            // PrintTicketItemType from the AAR — manual §12 only lists
            // text-based items but the enum has more entries).
            //
            // Falls back to plain-text URL if QR generation throws (e.g.
            // ZXing OOM on extremely long URLs) so the customer can still
            // type the link.
            if (!receiptUrl.isNullOrBlank()) {
                add(PrintTicketItemRequest(type = PrintTicketItemType.SPACER, lines = 1))
                // Por palabras al ancho de la Nexgo: con 32 letras el papel la partía a media palabra (hz:abdd85a0:D2).
                val leyenda = if (autofacturaAvailable) "Escanea para tu ticket y factura" else "Escanea para tu ticket digital"
                TextosDelPie.partirPorPalabras(leyenda, TextosDelPie.ANCHO_NEXGO).forEach { renglon ->
                    add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = renglon, style = centerNormal))
                }
                val qrItem = buildQrImageItem(receiptUrl)
                if (qrItem != null) {
                    add(qrItem)
                } else {
                    // QR generation failed — surface URL as text so the
                    // customer still has the link.
                    add(
                        PrintTicketItemRequest(
                            type = PrintTicketItemType.PARAGRAPH,
                            text = receiptUrl,
                            style = centerSmall,
                        )
                    )
                }
            }

            // ── Closing ────────────────────────────────────────────────
            add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))
            // hz:41d22374:D2: los textos del negocio (p. ej. su política de cambios) en lugar del «Gracias» fijo, partidos a
            // [TextosDelPie.ANCHO_NEXGO] (letra de ancho variable). Sin textos bajados, el «Gracias por su compra» de siempre, en
            // negritas; un diseño sin textos no imprime nada ni un segundo separador.
            if (textosDelPie == null) {
                add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = TextosDelPie.GRACIAS, style = centerNormalBold))
                add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))
            } else {
                val renglones = TextosDelPie.renglones(textosDelPie, TextosDelPie.ANCHO_NEXGO)
                addAll(ImpresoraAngelPay.piezasDelPie(renglones)) // las mismas piezas que la copia desde «Pagos»
                if (renglones.isNotEmpty()) add(PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER))
            }
            if (!appVersionName.isNullOrBlank()) {
                add(
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TEXT,
                        text = "AVOQADO TPV v$appVersionName",
                        style = centerSmall,
                    )
                )
            }
            add(PrintTicketItemRequest(type = PrintTicketItemType.SPACER, lines = 3))
        }

        return PrintTicketRequest(header = header, body = body, footer = footer)
    }

    /**
     * Compose the "Forma de pago" line. Matches the PAX recipe but tolerates
     * AngelPay's lack of card details — falls back to "TARJETA" when the SDK
     * didn't surface brand/PAN/entry mode (manual §5 PaymentResult does not
     * include those fields in 1.0.8).
     */
    private fun buildPaymentMethodText(
        cardBrand: String?,
        maskedPan: String?,
        entryMode: String?,
    ): String {
        val brand = cardBrand?.trim().orEmpty()
        val pan = maskedPan?.trim().orEmpty()
        val entry = entryMode?.trim().orEmpty()
        return when {
            brand.isNotEmpty() && pan.isNotEmpty() && entry.isNotEmpty() -> "$brand $pan ($entry)"
            brand.isNotEmpty() && pan.isNotEmpty() -> "$brand $pan"
            brand.isNotEmpty() -> brand
            else -> "TARJETA"
        }
    }

    /**
     * Join address fragments into one printable line. Mirrors the helper
     * inside [com.jaac.avoqado_tpv.core.printer.PrinterManager.buildAddressLine].
     */
    private fun buildAddressLine(
        address: String?,
        city: String?,
        state: String?,
        zipCode: String?,
    ): String? {
        val addressLine = address?.trim().orEmpty()
        val cityStateZip = listOfNotNull(
            city?.trim()?.takeIf { it.isNotEmpty() },
            state?.trim()?.takeIf { it.isNotEmpty() },
            zipCode?.trim()?.takeIf { it.isNotEmpty() },
        ).joinToString(" ")
        return when {
            addressLine.isNotEmpty() && cityStateZip.isNotEmpty() -> "$addressLine, $cityStateZip"
            addressLine.isNotEmpty() -> addressLine
            cityStateZip.isNotEmpty() -> cityStateZip
            else -> null
        }
    }

    /**
     * Build the ticket printed from the SuperAdmin "Reconciliación con el
     * Procesador" screen, where the only available data is a
     * [UnifiedTransaction] returned by the SDK's transaction history
     * lookup (no payment context). Lighter than [buildPaymentTicket].
     */
    fun buildHistoryTicket(transaction: UnifiedTransaction): PrintTicketRequest {
        val centerBold = PrintStyleRequest(
            alignment = PrintAlignmentRequest.CENTER,
            isBold = true,
            fontSize = PrintFontSizeRequest.LARGE,
        )
        val normal = PrintStyleRequest()

        return PrintTicketRequest(
            header = listOf(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TEXT,
                    text = "AVOQADO TPV",
                    style = centerBold,
                ),
                PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER),
            ),
            body = listOf(
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TWO_COLUMNS,
                    left = "Referencia",
                    right = transaction.reference,
                    style = normal,
                ),
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TWO_COLUMNS,
                    left = "Monto",
                    right = formatMoney(transaction.amount),
                ),
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TWO_COLUMNS,
                    left = "Autorización",
                    right = transaction.authorizationCode.ifBlank { "-" },
                ),
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TWO_COLUMNS,
                    left = "Estatus",
                    right = transaction.status.ifBlank { "-" },
                ),
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TWO_COLUMNS,
                    left = "Tarjeta",
                    right = listOfNotNull(transaction.cardType, transaction.last4?.let { "****$it" })
                        .joinToString(" ")
                        .ifBlank { "-" },
                ),
                PrintTicketItemRequest(type = PrintTicketItemType.SPACER, lines = 3),
            ),
            footer = emptyList(),
        )
    }

    /**
     * Ticket de PAGO RECHAZADO — el papel que se entrega cuando el banco NO autoriza.
     *
     * Hoy un rechazo sólo se ve en pantalla y se va al cerrar el diálogo: el cliente se queda
     * sin nada en la mano y el comerciante sin evidencia de por qué no pasó. Si el cliente
     * reclama ("sí tengo fondos"), no hay a qué apelar. Se copió de Blumon, que sí imprime sus
     * rechazos — verificado decompilando su app oficial `app_pax_1.8.0.0_SANDBOX`, que arma un
     * ticket con marca, últimos 4, comercio, fecha, hora y motivo. Es la única práctica suya
     * que valía la pena adoptar: su SDK no tiene reintentos ni cola offline, nosotros sí.
     *
     * 🔴 DOS INVARIANTES, los dos con test que los fija:
     *
     *  1. NO se puede confundir con un comprobante de pago. Encabezado "PAGO RECHAZADO",
     *     cierre "NO SE REALIZO EL CARGO", y JAMÁS un código de autorización — en un rechazo
     *     viene vacío, que es precisamente cómo se detecta. Si los dos papeles se parecen,
     *     alguien se va sin pagar creyendo que pagó.
     *  2. NUNCA el número de tarjeta completo. Sólo los últimos 4.
     */
    fun buildDeclineTicket(
        // null = no se sabe cuánto se intentó (D2: pantalla recreada sin poder leer el cobro): se OMITE la línea, nunca «$0.00».
        amount: BigDecimal?,
        reason: String?,
        sdkCode: String? = null,
        last4: String? = null,
        cardBrand: String? = null,
        venueName: String? = null,
        staffName: String? = null,
        terminalSerial: String? = null,
        venueTimeZone: java.util.TimeZone = java.util.TimeZone.getTimeZone(com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO),
    ): PrintTicketRequest {
        val centerBold = PrintStyleRequest(
            alignment = PrintAlignmentRequest.CENTER,
            isBold = true,
            fontSize = PrintFontSizeRequest.LARGE,
        )
        val center = PrintStyleRequest(alignment = PrintAlignmentRequest.CENTER)
        val fecha = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale("es", "MX"))
            .apply { timeZone = venueTimeZone }
            .format(java.util.Date())

        val tarjeta = listOfNotNull(
            cardBrand?.takeIf { it.isNotBlank() },
            last4?.takeIf { it.isNotBlank() }?.let { "****$it" },
        ).joinToString(" ")

        return PrintTicketRequest(
            header = listOf(
                PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = "PAGO RECHAZADO", style = centerBold),
                venueName?.takeIf { it.isNotBlank() }?.let {
                    PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = it, style = center)
                },
                PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER),
            ).filterNotNull(),
            body = listOfNotNull(
                PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS, left = "Fecha", right = fecha),
                staffName?.takeIf { it.isNotBlank() }?.let {
                    PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS, left = "Cajero", right = it)
                },
                terminalSerial?.takeIf { it.isNotBlank() }?.let {
                    PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS, left = "Terminal", right = it)
                },
                amount?.let {
                    PrintTicketItemRequest(
                        type = PrintTicketItemType.TWO_COLUMNS,
                        left = "Monto intentado",
                        right = formatMoney(it),
                    )
                },
                // Si no hay datos de tarjeta se OMITE la línea; imprimir "Tarjeta: -" no le
                // sirve a nadie y ensucia el papel.
                tarjeta.takeIf { it.isNotBlank() }?.let {
                    PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS, left = "Tarjeta", right = it)
                },
                PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER),
                PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = "MOTIVO"),
                PrintTicketItemRequest(
                    type = PrintTicketItemType.TEXT,
                    // Sin motivo se imprime igual: un ticket sin razón sigue siendo mejor que
                    // ningún ticket, porque al menos deja constancia del intento.
                    text = reason?.takeIf { it.isNotBlank() } ?: "El banco no autorizó la transacción",
                ),
                sdkCode?.takeIf { it.isNotBlank() }?.let {
                    PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS, left = "Código", right = it)
                },
            ),
            footer = listOf(
                PrintTicketItemRequest(type = PrintTicketItemType.DIVIDER),
                // 🔴 La línea que evita el malentendido caro.
                PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = "NO SE REALIZO EL CARGO", style = centerBold),
                PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = "Solicita otra forma de pago", style = center),
                PrintTicketItemRequest(type = PrintTicketItemType.SPACER, lines = 3),
            ),
        )
    }

    private fun formatMoney(value: BigDecimal): String =
        "$" + String.format(Locale.US, "%,.2f", value)

    /** Overload for [UnifiedTransaction.amount] which uses `Double`. */
    private fun formatMoney(value: Double): String =
        "$" + String.format(Locale.US, "%,.2f", value)

    /**
     * Build an [PrintTicketItemRequest] with the receipt URL encoded as a
     * QR code (PNG → base64). Returns null if either the bitmap or its
     * base64 encoding fails so the caller can fall back to plain text.
     *
     * Reuses the same QR pipeline that [com.jaac.avoqado_tpv.core.printer.PrinterManager.generateQrBitmap]
     * uses for PAX (ZXing, RGB_565, ErrorCorrectionLevel.M, margin 1) so
     * both terminal families render visually identical QRs.
     */
    private fun buildQrImageItem(content: String): PrintTicketItemRequest? {
        val bitmap = generateQrBitmap(content) ?: return null
        return try {
            val base64 = bitmap.toPngBase64() ?: return null
            PrintTicketItemRequest(
                type = PrintTicketItemType.IMAGE_BASE64,
                imageBase64 = base64,
                // 200px matches PrinterManager's centerBitmap target for PAX
                // (PAPER_WIDTH on most thermal printers is 384px → 200 is a
                // safe centered footprint without scaling artifacts).
                targetWidthPx = 200,
            )
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun generateQrBitmap(content: String, size: Int = 200): Bitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    pixels[y * width + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        } catch (e: Exception) {
            Timber.w(e, "🔶 [AngelPayTicketBuilder] QR bitmap generation failed for content len=%d", content.length)
            null
        }
    }

    private fun Bitmap.toPngBase64(): String? = try {
        ByteArrayOutputStream().use { stream ->
            compress(Bitmap.CompressFormat.PNG, 100, stream)
            Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        }
    } catch (e: Exception) {
        Timber.w(e, "🔶 [AngelPayTicketBuilder] PNG/base64 encoding failed")
        null
    }

    /** Un nombre que no cabe junto a su importe va arriba, completo y sin cortar palabras, y el importe abajo a la derecha. */
    private fun MutableList<PrintTicketItemRequest>.dosColumnas(nombre: String, importe: String, estilo: PrintStyleRequest) {
        if (nombre.length + 1 + importe.length <= TextosDelPie.ANCHO_NEXGO) {
            add(PrintTicketItemRequest(type = PrintTicketItemType.TWO_COLUMNS, left = nombre, right = importe, style = estilo))
            return
        }
        TextosDelPie.partirComoVino(nombre, TextosDelPie.ANCHO_NEXGO).forEach {
            add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = it, style = estilo))
        }
        add(PrintTicketItemRequest(type = PrintTicketItemType.TEXT, text = importe, style = PrintStyleRequest(alignment = PrintAlignmentRequest.RIGHT)))
    }
}
