package com.jaac.avoqado_tpv.core.printer

import com.jaac.avoqado_tpv.features.payment.domain.model.OrderNumberFormatter
import android.content.Context
import android.os.SystemClock
import android.graphics.Bitmap
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.R
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.ImpresionNoEmpezada
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.avisoDeLaCopia
import com.jaac.avoqado_tpv.features.payment.domain.textoDeMeses
import com.pax.dal.IDAL
import com.pax.neptunelite.api.NeptuneLiteUser
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Manager for PAX thermal printer access via Neptune SDK.
 *
 * **Why bypass Blumon SDK:**
 * - Blumon SDK's `getPrinter()` returns `null` (not implemented in version 1.11.0.2)
 * - Need direct access to PAX Neptune API for receipt printing
 *
 * **Implementation:**
 * - Uses `NeptuneLiteUser.getInstance().getDal(context)` to get IDAL
 * - Accesses `IPrinter` directly from IDAL
 * - Formats receipt text for thermal printer (ESC/POS compatible)
 *
 * **Injection:**
 * ```kotlin
 * @HiltViewModel
 * class PaymentViewModel @Inject constructor(
 *     private val printerManager: PrinterManager
 * )
 * ```
 *
 * **Usage:**
 * ```kotlin
 * printerManager.printReceipt(
 *     receiptUrl = "https://api.avoqado.io/receipt/abc123",
 *     amount = "500.00",
 *     authCode = "123456"
 * )
 * ```
 */
@Singleton
class PrinterManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureStorage: SecureStorage,
    private val angelPaySdkGateway: Provider<AngelPaySdkGateway>,
) {
    /** Venue timezone for formatting dates on receipts */
    private val venueTimeZone: java.util.TimeZone
        get() = java.util.TimeZone.getTimeZone(VenueTimeZone.get(secureStorage))

    private companion object {
        private const val LINE_WIDTH = 32
        private const val PAPER_WIDTH = 384
        private const val LOGO_WIDTH = 220
    }

    /**
     * 🔴 Esta clase habla con la impresora **de PAX** (Neptune / `com.pax.dal`). En una Nexgo
     * ese SDK no existe: tocarlo tumbaba la app.
     *
     * Crash real (Crashlytics `271f0dd…`, 31 eventos / 3 terminales, desde 2.4.2-nexgo-prod):
     * un cajero de una Nexgo tocaba "Imprimir" en Reportes y la app se cerraba con
     * `UnsatisfiedLinkError: couldn't find "libDeviceConfig.so"` — la librería nativa de PAX,
     * que en ese hardware no está.
     *
     * Los `try/catch` de abajo existían justo para eso y **no servían**: `UnsatisfiedLinkError`
     * es un `Error`, no una `Exception`, así que `catch (e: Exception)` no lo atrapa y el
     * fallo escapaba del `lazy` hasta matar el proceso. Por eso se atrapa `Throwable`.
     *
     * Y antes de eso, el corte de raíz: en las Nexgo Neptune ni siquiera se toca. Ahí la
     * impresora es [ImpresoraAngelPay] (SDK de AngelPay), que recibe el mismo dictado que la PAX.
     *
     * Mismo criterio que `UpdateCheckManager`: el corte va por **procesador**
     * (`ENABLE_PAX_SDK`), no por modelo de dispositivo ni por package.
     */
    private val esHardwarePax: Boolean = BuildConfig.ENABLE_PAX_SDK

    /**
     * Por qué no hay impresora, dicho con la verdad de ESTA terminal.
     *
     * 🔴 Existía UN solo texto para dos hardwares distintos, y en el que no es PAX era
     * falso: a un cajero de una Nexgo se le pedía "verifica que el dispositivo PAX esté
     * correctamente configurado" — un aparato que no tiene y que no puede revisar. Lo
     * manda a buscar una causa inexistente mientras el cliente espera.
     *
     * Estaba copiado en 10 sitios, que es como se fabrica un arreglo a medias: se
     * corrigen unos y los otros siguen mintiendo. Ahora vive aquí y sólo aquí.
     *
     * En una Nexgo todo imprime por [ImpresoraAngelPay]; sólo falta impresora en los modelos
     * que no la traen (N62). Hasta la 2.12.4 el texto decía «Esta terminal no imprime desde
     * Avoqado. Pídele el corte a una terminal PAX», porque el corte no tenía camino en la Nexgo.
     */
    internal val motivoSinImpresora: String
        get() = if (!esHardwarePax) {
            "Esta terminal no tiene impresora."
        } else {
            "Impresora no disponible. Verifica que el dispositivo PAX esté correctamente configurado."
        }

    private val dal: IDAL? by lazyQueReintenta {
        if (!esHardwarePax) {
            Timber.i("🖨️ [Printer] Terminal sin hardware PAX — impresora nativa no disponible")
            return@lazyQueReintenta null
        }
        try {
            val instance = NeptuneLiteUser.getInstance().getDal(context)
            Timber.d("✅ IDAL instance obtained successfully")
            instance
        } catch (t: Throwable) {
            // Throwable, no Exception: un SDK nativo ausente tira Error (UnsatisfiedLinkError).
            Timber.e(t, "❌ Failed to get IDAL from Neptune SDK")
            null
        }
    }

    // D661 (Ruling 69 b): un arranque fallido no se queda guardado hasta reiniciar la app: el siguiente papel lo intenta otra vez.
    private val impresoraPax: ImpresoraTermica? by lazyQueReintenta {
        if (!esHardwarePax) return@lazyQueReintenta null
        try {
            dal?.getPrinter()?.also {
                it.init()
                Timber.d("✅ Printer initialized successfully")
            }?.let(::ImpresoraPax)
        } catch (t: Throwable) {
            // Ver `dal`: `it.init()` es la línea que tumbaba la app en Nexgo.
            Timber.e(t, "❌ Failed to initialize printer")
            null
        }
    }

    /**
     * La impresora de ESTA terminal. En PAX, la de Neptune (la misma de siempre). En Nexgo, una
     * [ImpresoraAngelPay] NUEVA por impresión: junta el dictado y lo manda como un ticket por el
     * SDK de AngelPay. Las impresiones de abajo no saben cuál les tocó.
     */
    private val printer: ImpresoraTermica?
        get() = if (esHardwarePax) impresoraPax else ImpresoraAngelPay.paraEstaTerminal()

    /**
     * 🔴 La PAX tiene UNA impresora ([impresoraPax]) y cada impresión la usa de `init()` a `start()`. Sin candado, dos a la vez
     * se encimaban: el `init()` de una borra lo que la otra ya dictó (el recibo baja el logo a media impresión), sale un papel
     * revuelto y el `start()` contesta 0 igual — la comanda de apoyo de un folio (P4, hilo de IO) se daba por impresa (R83).
     * Cada `print*` toma este candado de principio a fin. Esperar es bloquear el hilo: nadie imprime desde Main.
     * En la Nexgo cada impresión ya trae su propia [ImpresoraAngelPay]; el candado sólo las pone en fila.
     */
    private val candado = Any()

    /** El mismo dictado provisional usa la impresora existente de PAX o de Nexgo. */
    fun printLocalShiftSummary(summary: com.jaac.avoqado_tpv.features.shift.presentation.CajaLocalPresentation): Result<Unit> = synchronized(candado) { try {
        val device = printer
        if (device == null) Result.failure(Exception(motivoSinImpresora))
        else {
            device.init()
            device.printBitmap(renderLocalShiftSummary(summary.paper()))
            device.printStr("\n\n\n", null)
            val result = device.start()
            if (result == 0) Result.success(Unit)
            else Result.failure(Exception("No se pudo imprimir el resumen provisional (código: $result). Vuelve a intentar."))
        }
    } catch (error: Exception) { Result.failure(error) } }

    /**
     * Print Mexican fiscal-style receipt (Toast/Square/Clip adapted for Mexico).
     *
     * **Receipt Layout:**
     * ```
     *      [AVOQADO LOGO]
     *       Nombre del Venue
     * RFC: ABC123456789
     * Dirección del venue
     *
     * ================================
     * FOLIO: ORD-123
     * FECHA: 10/11/2025  13:03:27
     * CAJERO: Juan Pérez
     * ================================
     *
     * CANT  DESCRIPCION      IMPORTE
     * --------------------------------
     * 2     Pizza Margherit  $360.00
     * 1     Coca-Cola         $35.00
     * 3     Alitas Buffalo   $270.00
     * --------------------------------
     *
     * Subtotal:              $665.00 MXN
     * IVA incluido cuando aplica
     * Propina:                $66.50 MXN
     * --------------------------------
     *                  TOTAL: $731.50
     * ================================
     *
     * Forma de pago: Mastercard ****7182
     * Autorizacion: ABC123
     * Referencia: 757355196496
     *
     * --------------------------------
     *   ESTE NO ES UN COMPROBANTE
     *           FISCAL
     * --------------------------------
     *
     *     [QR CODE]
     * Escanea para recibo digital
     *
     * ================================
     *     Gracias por su compra
     * ================================
     *   AVOQADO TPV vX.X.X
     * ```
     *
     * @param receiptUrl URL of digital receipt (for QR code) - NULL if backend registration failed
     * @param amount TOTAL payment amount (already includes tip if applicable)
     * @param authCode Authorization code from payment processor
     * @param tipAmount Tip amount (for display only - NOT added to amount since it's already included)
     * @param cardDetails Optional card information (brand, masked PAN, entry mode)
     * @param referenceNumber Optional reference number from processor
     * @param venueName Business/venue name for receipt header
     * @param venueLogoUrl Venue logo URL (fallback to Avoqado)
     * @param venueLegalName Venue legal name (razon social)
     * @param venueRfc Venue RFC for fiscal compliance
     * @param venueAddress Venue address
     * @param venueCity Venue city (place of issue)
     * @param venueState Venue state (place of issue)
     * @param venueZipCode Venue zip code (place of issue)
     * @param staffName Cashier/staff name
     * @param orderNumber Order number (FOLIO) for receipt
     * @param orderItems Order items list for itemized receipt
     * @param discountAmount Discount applied to order
     * @param isRefund True if this is a refund transaction
     * @return Result.success if printed, Result.failure if printer unavailable/error
     */
    fun printReceipt(
        receiptUrl: String?,  // ✅ FIX: Nullable for generic receipts when backend fails
        amount: String,  // ⚠️ TOTAL amount (already includes tip if applicable)
        authCode: String,
        tipAmount: String? = null,  // Tip amount (for display only - NOT added to amount)
        cardDetails: com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails? = null,
        referenceNumber: String? = null,
        venueName: String? = null,  // 🆕 Venue/business name
        venueLogoUrl: String? = null,  // 🆕 Venue logo URL (fallback to Avoqado)
        venueLegalName: String? = null,  // 🆕 Venue legal name (razon social)
        venueRfc: String? = null,
        venueRegimenFiscal: String? = null, // hz:41d22374:D3: debajo del RFC
        venueAddress: String? = null,
        venueCity: String? = null,
        venueState: String? = null,
        venueZipCode: String? = null,
        staffName: String? = null,  // 🆕 Cashier/staff name
        orderNumber: String? = null,  // 🆕 Order number (FOLIO)
        orderItems: List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>? = null,  // 🆕 Order items (for itemized receipt)
        discountAmount: String? = null,  // 🆕 Discount applied to order
        isRefund: Boolean = false,  // 💸 Refund mode - changes header and labels
        isPortabilidad: Boolean? = null,  // 📱 Serialized inventory: null=not serialized, false=línea nueva, true=portabilidad
        serialNumber: String? = null,  // 📱 ICCID/serial number for serialized inventory receipt
        categoryName: String? = null,  // 📱 Category name for serialized inventory receipt
        autofacturaAvailable: Boolean = false,  // 🧾 Backend flag: same QR, caption mentions autofactura
        serviceChargeAmount: String? = null,  // T11: importe explícito, opcional para llamadores anteriores
        ventaGuardadaSinConexion: Boolean = false,
        // hz:41d22374:D2: los del MISMO negocio que la razón social (D50); null = «Gracias por su compra» como siempre.
        textosDelPie: List<TextoDelPie>? = null,
        // hz:eee2741e:D3: los nombres que suman `discountAmount`; null o si no cuadran = «Descuento» como siempre.
        descuentos: List<com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre>? = null,
    ): Result<Unit> {
        return synchronized(candado) { try {
            val totalValue = amount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
            val tipValue = if (isRefund) java.math.BigDecimal.ZERO else (tipAmount?.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO)
            val discountValue = discountAmount?.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
            // Validar antes de iniciar el dispositivo: un cargo ilegible no produce papel parcial.
            val cargoValue = if (isRefund || serviceChargeAmount == null) java.math.BigDecimal.ZERO
                else serviceChargeAmount.toBigDecimal()
            val papel = if (isRefund) null else TotalesDelCobro.desdeLoCobrado(
                total = totalValue,
                propina = tipValue,
                descuento = discountValue,
                renglones = orderItems.orEmpty().map { it.totalPrice },
                cargo = cargoValue,
            )
            val printerInstance = printer ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            Timber.i("🖨️ [Printer] Starting professional receipt print")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER - Venue logo (fallback to Avoqado)
            // ========================================
            printLogo(printerInstance, venueLogoUrl)

            // ========================================
            // VENUE INFO (Mexican fiscal receipt style)
            // ========================================
            printVenueInfo(
                printerInstance = printerInstance,
                venueName = venueName,
                venueLegalName = venueLegalName,
                venueRfc = venueRfc,
                venueRegimenFiscal = venueRegimenFiscal,
                venueAddress = venueAddress,
                venueCity = venueCity,
                venueState = venueState,
                venueZipCode = venueZipCode
            )

            printerInstance.printStr("================================\n", null)

            // Date & Time + Order info line
            val dateFormat = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale("es", "MX")).apply { timeZone = venueTimeZone }
            val timeFormat = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale("es", "MX")).apply { timeZone = venueTimeZone }
            val now = java.util.Date()
            val currentDate = dateFormat.format(now)
            val currentTime = timeFormat.format(now)

            // FOLIO (order number) and FECHA
            if (!orderNumber.isNullOrBlank()) {
                // hz:5aca39b0:D2: el mismo folio corto de la pantalla, no el número largo.
                printerInstance.printStr("FOLIO: ${OrderNumberFormatter.display(orderNumber)}\n", null)
            }
            printerInstance.printStr("FECHA: $currentDate  $currentTime\n", null)

            // Cajero (cashier)
            if (staffName != null) {
                printerInstance.printStr("CAJERO: $staffName\n", null)
            }

            // 📱 Sale type for serialized inventory (portabilidad vs línea nueva)
            if (isPortabilidad != null) {
                val saleType = if (isPortabilidad) "PORTABILIDAD" else "LINEA NUEVA"
                printerInstance.printStr("TIPO: $saleType\n", null)
            }

            // 📱 Serial number (ICCID) and category for serialized inventory
            if (!serialNumber.isNullOrBlank()) {
                if (!categoryName.isNullOrBlank()) {
                    printerInstance.printStr("PRODUCTO: $categoryName\n", null)
                }
                printerInstance.printStr("ICCID: $serialNumber\n", null)
            }

            printerInstance.printStr("================================\n\n", null)

            // ========================================
            // 📦 ORDER ITEMS TABLE (Mexican format: CANT | DESCRIPCION | IMPORTE)
            // ========================================
            if (!orderItems.isNullOrEmpty() && serialNumber.isNullOrBlank()) {
                // Table header
                printerInstance.printStr("CANT  DESCRIPCION      IMPORTE\n", null)
                printerInstance.printStr("--------------------------------\n", null)

                // Print each item
                orderItems.forEach { item ->
                    // Format: "2     Pizza Margherita   $360.00"
                    TotalesDelCobro.renglonesDelProducto(item.quantity.toString(), item.productName, item.formattedTotalPrice)
                        .forEach { printerInstance.printStr("$it\n", null) }

                    // Modifiers (if any) - indented
                    if (item.modifiers.isNotEmpty()) {
                        item.modifiers.forEach { modifier ->
                            val modDesc = "  + ${modifier.name}".take(22).padEnd(22, ' ')
                            val modPrice = modifier.formattedPrice.padStart(10, ' ')
                            printerInstance.printStr("$modDesc$modPrice\n", null)
                        }
                    }

                    // Notes (if any) - indented
                    if (!item.notes.isNullOrBlank()) {
                        TotalesDelCobro.renglonesDeNota(item.notes).forEach { printerInstance.printStr("$it\n", null) }
                    }
                }

                printerInstance.printStr("--------------------------------\n", null)
            }

            // ========================================
            // TRANSACTION DETAILS (Fixed: amount ALREADY includes tip)
            // ========================================
            // ⚠️ CRITICAL FIX: 'amount' is the TOTAL (already includes tip from calculateTotal())

            // 💸 Different display for refunds vs sales
            if (isRefund) {
                printerInstance.printStr("Reembolso:".padEnd(22, ' ') + "\$${formatDecimal(totalValue)} MXN\n", null)
                printerInstance.printStr("================================\n", null)
                printerInstance.printStr("TOTAL REEMBOLSO:".padEnd(16, ' ') + "\$${formatDecimal(totalValue)} MXN\n", null)
            } else {
                // IVA por producto, plan 7a (A7-R6): Subtotal BRUTO → Descuento (sólo si > 0) → leyenda del IVA → Propina →
                // TOTAL = lo cobrado, como el papel de las apps. Antes el subtotal ya era neto y «DESC. C/IMP.» salía siempre: con
                // descuento no sumaba. El descuento sólo se desglosa si la cuenta cuadra EXACTO con lo cobrado (TotalesDelCobro).
                TotalesDelCobro.renglonesPax(requireNotNull(papel), leyenda = LeyendaIva.renglonesDelTicket(esDevolucion = isRefund), descuentos = descuentos)
                    .forEach { printerInstance.printStr("$it\n", null) }
                printerInstance.printStr("--------------------------------\n", null)
                printerInstance.printStr(rightAlign("TOTAL: \$${formatDecimal(totalValue)}") + "\n", null)
            }
            printerInstance.printStr("================================\n\n", null)

            if (!isRefund) {
                // hz:5aca39b0:D3: el importe con letra pasa de un renglón; se parte por palabras, no donde corte el papel.
                TextosDelPie.partirPorPalabras(amountToWordsEs(totalValue), if (esHardwarePax) TextosDelPie.ANCHO else TextosDelPie.ANCHO_NEXGO)
                    .forEach { printerInstance.printStr("$it\n", null) }
                printerInstance.printStr("\n", null)
            }

            // ========================================
            // PAYMENT METHOD
            // ========================================
            val isCash = cardDetails?.isCash == true
            val paymentMethod = if (isCash) {
                "EFECTIVO"
            } else if (cardDetails != null) {
                "${cardDetails.cardBrand.displayName} ${cardDetails.maskedPan}\n${cardDetails.entryMode.displayName}" +
                    cardDetails.meses?.let { "\n${textoDeMeses(it)}" }.orEmpty()
            } else {
                "TARJETA"
            }
            printerInstance.printStr("Forma de pago: $paymentMethod\n", null)

            // Authorization & Reference
            if (!isCash) {
                printerInstance.printStr("Autorización: $authCode\n", null)
                if (referenceNumber != null) {
                    printerInstance.printStr("Referencia: $referenceNumber\n", null)
                }
            }
            printerInstance.printStr("\n", null)

            // ========================================
            // La venta local se imprime desde su snapshot, incluso si todavía no hay folio/QR.
            if (ventaGuardadaSinConexion) {
                printerInstance.printStr("Venta guardada sin conexión\n\n", null)
            }

            // FISCAL DISCLAIMER (Mexican requirement)
            // ========================================
            printerInstance.printStr("--------------------------------\n", null)
            printerInstance.printStr("  ESTE NO ES UN COMPROBANTE\n", null)
            printerInstance.printStr("          FISCAL\n", null)
            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // QR CODE (for digital receipt/invoicing)
            // ========================================
            imprimirQrDelRecibo(printerInstance, receiptUrl, autofacturaAvailable)

            // ========================================
            // FOOTER
            // ========================================
            printerInstance.printStr("================================\n", null)
            // hz:41d22374:D2: los bloques «Texto» del Diseño del ticket (p. ej. la política de cambios) en lugar del «Gracias»
            // fijo; si la terminal nunca los bajó, sale «Gracias por su compra» como siempre. Una devolución no lleva la política
            // de cambios: conserva su «Gracias» (el alcance es el ticket de venta).
            imprimirTextosDelPie(printerInstance, if (isRefund) null else textosDelPie)
            printerInstance.printStr("${centerText("AVOQADO TPV v${BuildConfig.VERSION_NAME}")}\n", null)
            printerInstance.printStr("\n\n\n", null) // Feed paper

            // Start printing
            val printResult = printerInstance.start()

            if (printResult == 0) {
                Timber.i("✅ [Printer] Professional receipt printed successfully")
                Result.success(Unit)
            } else {
                Timber.w("⚠️ [Printer] Print returned code: $printResult")
                Result.failure(Exception(textoDeLaImpresora(printResult) ?: "Error al imprimir (código: $printResult)"))  // D19: start() da los mismos códigos
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print receipt")
            Result.failure(
                Exception("Error al imprimir: ${e.message ?: "Error desconocido"}")
            )
        } }
    }

    /**
     * hz:41d22374:D2: los textos del pie del negocio y su separador de cierre; «Gracias por su compra» si nunca se bajaron y
     * nada (ni el separador) si el diseño no tiene textos. En la Nexgo se parten más cortos (letra de ancho variable) y los
     * espacios a 32 son los que [TicketDictado] lee como centrado o derecha.
     */
    private fun imprimirTextosDelPie(printerInstance: ImpresoraTermica, textos: List<TextoDelPie>?) {
        val renglones = TextosDelPie.renglones(textos, if (esHardwarePax) TextosDelPie.ANCHO else TextosDelPie.ANCHO_NEXGO)
        if (renglones.isEmpty()) return
        // En la Nexgo, piezas con su alineación (Codex r2 #3); en la PAX, espacios en su letra de ancho fijo.
        if (printerInstance is ImpresoraAngelPay) printerInstance.textosDelPie(renglones)
        else renglones.forEach { (renglon, alineacion) -> printerInstance.printStr("${TextosDelPie.acomodar(renglon, alineacion)}\n", null) }
        printerInstance.printStr("================================\n", null)
    }

    private fun centerText(text: String, width: Int = LINE_WIDTH): String {
        val trimmed = text.take(width)
        val padding = (width - trimmed.length) / 2
        return " ".repeat(padding.coerceAtLeast(0)) + trimmed
    }

    private fun rightAlign(text: String, width: Int = LINE_WIDTH): String {
        val trimmed = text.take(width)
        val padding = width - trimmed.length
        return " ".repeat(padding.coerceAtLeast(0)) + trimmed
    }

    private fun wrapText(text: String, maxLineWidth: Int = LINE_WIDTH): List<String> {
        if (text.length <= maxLineWidth) return listOf(text)
        val words = text.split(" ")
        val lines = mutableListOf<String>()
        var currentLine = ""
        for (word in words) {
            val candidate = if (currentLine.isEmpty()) word else "$currentLine $word"
            if (candidate.length <= maxLineWidth) {
                currentLine = candidate
            } else {
                if (currentLine.isNotEmpty()) {
                    lines.add(currentLine)
                }
                currentLine = word
            }
        }
        if (currentLine.isNotEmpty()) {
            lines.add(currentLine)
        }
        return lines
    }

    private fun buildAddressLine(
        address: String?,
        city: String?,
        state: String?,
        zipCode: String?
    ): String? {
        val addressLine = address?.trim().orEmpty()
        val cityStateZip = listOfNotNull(
            city?.trim()?.takeIf { it.isNotEmpty() },
            state?.trim()?.takeIf { it.isNotEmpty() },
            zipCode?.trim()?.takeIf { it.isNotEmpty() }
        ).joinToString(" ")

        return when {
            addressLine.isNotEmpty() && cityStateZip.isNotEmpty() -> "$addressLine $cityStateZip"
            addressLine.isNotEmpty() -> addressLine
            cityStateZip.isNotEmpty() -> cityStateZip
            else -> null
        }
    }

    private fun printVenueInfo(
        printerInstance: ImpresoraTermica,
        venueName: String?,
        venueLegalName: String?,
        venueRfc: String?,
        venueRegimenFiscal: String?,
        venueAddress: String?,
        venueCity: String?,
        venueState: String?,
        venueZipCode: String?
    ) {
        val primaryName = venueLegalName?.takeIf { it.isNotBlank() } ?: venueName?.takeIf { it.isNotBlank() }
        // D50 (Codex r1 #2): la razón social del emisor suele pasar de 32 caracteres; se parte en renglones, no se corta.
        primaryName?.let { nombre -> wrapText(nombre).forEach { printerInstance.printStr("${centerText(it)}\n", null) } }

        if (!venueLegalName.isNullOrBlank() && !venueName.isNullOrBlank() && venueLegalName != venueName) {
            printerInstance.printStr("${centerText(venueName)}\n", null)
        }

        venueRfc?.takeIf { it.isNotBlank() }?.let { printerInstance.printStr("RFC: $it\n", null) }
        // hz:41d22374:D3 (CFF 29-A fr. I): clave y nombre, partidos por palabras (32 en la PAX; 28 en la Nexgo, de letra
        // variable); sin dato no sale «Régimen:» vacío.
        val anchoDelRegimen = if (esHardwarePax) LINE_WIDTH else TextosDelPie.ANCHO_NEXGO
        venueRegimenFiscal?.takeIf { it.isNotBlank() }?.let { r -> wrapText("Régimen: $r", anchoDelRegimen).forEach { printerInstance.printStr("$it\n", null) } }

        val addressLine = buildAddressLine(venueAddress, venueCity, venueState, venueZipCode)
        if (!addressLine.isNullOrBlank()) {
            printerInstance.printStr("LUGAR DE EXPEDICION\n", null)
            wrapText(addressLine).forEach { line ->
                printerInstance.printStr("$line\n", null)
            }
        }

        printerInstance.printStr("\n", null)
    }

    private fun amountToWordsEs(amount: java.math.BigDecimal): String {
        val scaled = amount.setScale(2, java.math.RoundingMode.HALF_UP)
        val pesos = scaled.toBigInteger().toLong()
        val cents = scaled.remainder(java.math.BigDecimal.ONE)
            .movePointRight(2)
            .abs()
            .toInt()
            .coerceIn(0, 99)

        val words = if (pesos == 0L) {
            "CERO"
        } else {
            apocopeMasculine(numberToWordsEs(pesos))
        }

        val pesoLabel = if (pesos == 1L) "PESO" else "PESOS"
        return "SON: $words $pesoLabel ${cents.toString().padStart(2, '0')}/100 M.N"
    }

    private fun apocopeMasculine(words: String): String {
        var result = words
        result = result.replace(" VEINTIUNO", " VEINTIUN")
        result = result.replace(" Y UNO", " Y UN")
        if (result.endsWith("UNO")) {
            result = result.dropLast(1) // UNO -> UN
        }
        return result
    }

    private fun numberToWordsEs(number: Long): String {
        if (number == 0L) return "CERO"
        if (number < 0) return "MENOS ${numberToWordsEs(-number)}"

        fun units(n: Long): String = when (n) {
            0L -> ""
            1L -> "UNO"
            2L -> "DOS"
            3L -> "TRES"
            4L -> "CUATRO"
            5L -> "CINCO"
            6L -> "SEIS"
            7L -> "SIETE"
            8L -> "OCHO"
            9L -> "NUEVE"
            else -> ""
        }

        fun tens(n: Long): String = when (n) {
            10L -> "DIEZ"
            11L -> "ONCE"
            12L -> "DOCE"
            13L -> "TRECE"
            14L -> "CATORCE"
            15L -> "QUINCE"
            16L -> "DIECISEIS"
            17L -> "DIECISIETE"
            18L -> "DIECIOCHO"
            19L -> "DIECINUEVE"
            20L -> "VEINTE"
            in 21..29 -> "VEINTI" + units(n - 20)
            30L -> "TREINTA"
            40L -> "CUARENTA"
            50L -> "CINCUENTA"
            60L -> "SESENTA"
            70L -> "SETENTA"
            80L -> "OCHENTA"
            90L -> "NOVENTA"
            else -> ""
        }

        fun hundreds(n: Long): String {
            if (n == 0L) return ""
            if (n == 100L) return "CIEN"
            val hundred = n / 100
            val remainder = n % 100
            val hundredWord = when (hundred) {
                1L -> "CIENTO"
                2L -> "DOSCIENTOS"
                3L -> "TRESCIENTOS"
                4L -> "CUATROCIENTOS"
                5L -> "QUINIENTOS"
                6L -> "SEISCIENTOS"
                7L -> "SETECIENTOS"
                8L -> "OCHOCIENTOS"
                9L -> "NOVECIENTOS"
                else -> ""
            }
            return if (remainder == 0L) {
                hundredWord
            } else {
                "$hundredWord ${numberToWordsEs(remainder)}"
            }
        }

        return when {
            number < 10 -> units(number)
            number < 30 -> tens(number)
            number < 100 -> {
                val ten = (number / 10) * 10
                val unit = number % 10
                if (unit == 0L) tens(ten) else "${tens(ten)} Y ${units(unit)}"
            }
            number < 1000 -> hundreds(number)
            number < 1_000_000 -> {
                val thousands = number / 1000
                val remainder = number % 1000
                val thousandsWord = if (thousands == 1L) "MIL" else "${numberToWordsEs(thousands)} MIL"
                if (remainder == 0L) thousandsWord else "$thousandsWord ${numberToWordsEs(remainder)}"
            }
            number < 1_000_000_000 -> {
                val millions = number / 1_000_000
                val remainder = number % 1_000_000
                val millionsWord = if (millions == 1L) "UN MILLON" else "${numberToWordsEs(millions)} MILLONES"
                if (remainder == 0L) millionsWord else "$millionsWord ${numberToWordsEs(remainder)}"
            }
            else -> {
                val billions = number / 1_000_000_000
                val remainder = number % 1_000_000_000
                val billionsWord = if (billions == 1L) "MIL MILLONES" else "${numberToWordsEs(billions)} MIL MILLONES"
                if (remainder == 0L) billionsWord else "$billionsWord ${numberToWordsEs(remainder)}"
            }
        }
    }

    private fun loadBitmapFromUrl(url: String): Bitmap? {
        return try {
            val connection = (URL(url).openConnection() as? HttpURLConnection) ?: return null
            try {
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.instanceFollowRedirects = true
                connection.doInput = true
                connection.connect()
                connection.inputStream.use { stream ->
                    val buffered = java.io.BufferedInputStream(stream)
                    android.graphics.BitmapFactory.decodeStream(buffered)
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Printer] Failed to load logo from URL")
            null
        }
    }

    private fun prepareLogoBitmap(originalLogo: Bitmap): Bitmap {
        val aspectRatio = originalLogo.height.toFloat() / originalLogo.width.toFloat()
        val targetHeight = (LOGO_WIDTH * aspectRatio).toInt()
        val scaledLogo = Bitmap.createScaledBitmap(originalLogo, LOGO_WIDTH, targetHeight, true)

        val logoWithWhiteBg = Bitmap.createBitmap(scaledLogo.width, scaledLogo.height, Bitmap.Config.RGB_565)
        val canvas = android.graphics.Canvas(logoWithWhiteBg)
        canvas.drawColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            isFilterBitmap = true
        }
        canvas.drawBitmap(scaledLogo, 0f, 0f, paint)

        return centerBitmap(logoWithWhiteBg, targetWidth = PAPER_WIDTH)
    }

    private fun printLogo(printerInstance: ImpresoraTermica, venueLogoUrl: String?) {
        try {
            val venueLogoBitmap = venueLogoUrl?.takeIf { it.isNotBlank() }?.let { loadBitmapFromUrl(it) }
            val fallbackLogo = android.graphics.BitmapFactory.decodeResource(
                context.resources,
                R.drawable.logo_avoqado_black
            )
            val logoToPrint = venueLogoBitmap ?: fallbackLogo

            if (logoToPrint != null) {
                val centeredLogo = prepareLogoBitmap(logoToPrint)
                printerInstance.printBitmap(centeredLogo)
                printerInstance.printStr("\n", null)
                Timber.d("✅ [Printer] Logo printed (${centeredLogo.width}x${centeredLogo.height})")
            } else {
                Timber.w("⚠️ [Printer] Logo bitmap is null, using text fallback")
                printerInstance.printStr("${centerText("AVOQADO")}\n", null)
            }
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Printer] Could not print logo, using text fallback")
            printerInstance.printStr("${centerText("AVOQADO")}\n", null)
        }
    }

    /**
     * Imprime el QR del recibo digital y SU LEYENDA. Devuelve `true` si el QR salió de verdad.
     *
     * 🔴 Dos defectos que esta función existe para cerrar, y los dos dejaban al cliente peor que
     * sin nada:
     *
     *  1. **La leyenda huérfana.** Estaba FUERA de la condición del bitmap: bastaba con que
     *     `receiptUrl` no fuera nulo para imprimir «Escanea para recibo y factura», aunque
     *     `generateQrBitmap` devolviera null o la generación lanzara. El cliente se queda buscando
     *     un código que nunca se imprimió. Ahora la leyenda sólo sale si el QR SALIÓ.
     *  2. **La cadena vacía.** La condición era `!= null`, y el cliente guarda `""` cuando el
     *     servidor responde sin recibo — entraba al bloque y ZXing fallaba con contenido vacío.
     *     `isNullOrBlank()` lo cubre (así lo hacía ya AngelPayTicketBuilder).
     *
     * Un solo sitio para los tres tickets que llevan QR (venta, kiosco y reimpresión del
     * historial): tenerlo copiado tres veces es cómo se llegó a que sólo uno supiera dibujarlo.
     */
    private fun imprimirQrDelRecibo(
        printerInstance: ImpresoraTermica,
        receiptUrl: String?,
        autofacturaAvailable: Boolean,
    ): Boolean {
        if (!QrDelRecibo.debeIntentarse(receiptUrl)) return false
        val url = receiptUrl ?: return false

        val qrImpreso = try {
            val qrBitmap = generateQrBitmap(url, size = 200)
            if (qrBitmap != null) {
                val centeredQr = centerBitmap(qrBitmap, targetWidth = PAPER_WIDTH)
                printerInstance.printBitmap(centeredQr)
                printerInstance.printStr("\n", null)
                Timber.d("✅ [Printer] QR del recibo impreso")
                true
            } else {
                Timber.w("⚠️ [Printer] El QR no se pudo generar — no se imprime la leyenda")
                false
            }
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Printer] Falló la impresión del QR — no se imprime la leyenda")
            false
        }

        if (qrImpreso) {
            printerInstance.printStr(QrDelRecibo.leyenda(autofacturaAvailable), null)
        }

        return qrImpreso
    }

    /**
     * Generate QR code bitmap from URL using ZXing library.
     *
     * @param content URL or text to encode
     * @param size QR code size in pixels (default: 200)
     * @return Bitmap of QR code, or null if generation failed
     */
    private fun generateQrBitmap(content: String, size: Int = 200): Bitmap? {
        return try {
            val hints = mapOf(
                com.google.zxing.EncodeHintType.MARGIN to 1, // Minimal margin
                com.google.zxing.EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M
            )

            val writer = com.google.zxing.qrcode.QRCodeWriter()
            val bitMatrix = writer.encode(content, com.google.zxing.BarcodeFormat.QR_CODE, size, size, hints)

            val width = bitMatrix.width
            val height = bitMatrix.height
            val pixels = IntArray(width * height)

            for (y in 0 until height) {
                for (x in 0 until width) {
                    pixels[y * width + x] = if (bitMatrix.get(x, y)) {
                        android.graphics.Color.BLACK
                    } else {
                        android.graphics.Color.WHITE
                    }
                }
            }

            Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to generate QR bitmap")
            null
        }
    }

    /**
     * Center a bitmap horizontally by adding white padding on both sides.
     *
     * @param source Original bitmap to center
     * @param targetWidth Target width for the centered bitmap (default: 384px for PAX printer)
     * @return New bitmap with centered content and white background
     */
    private fun centerBitmap(source: Bitmap, targetWidth: Int = PAPER_WIDTH): Bitmap {
        return try {
            // If source is already wider than target, return as-is
            if (source.width >= targetWidth) {
                return source
            }

            // Calculate left margin to center the bitmap
            val leftMargin = (targetWidth - source.width) / 2

            // Create new bitmap with target width
            val centeredBitmap = Bitmap.createBitmap(targetWidth, source.height, Bitmap.Config.RGB_565)

            // Fill with white background
            val canvas = android.graphics.Canvas(centeredBitmap)
            canvas.drawColor(android.graphics.Color.WHITE)

            // Draw source bitmap centered
            canvas.drawBitmap(source, leftMargin.toFloat(), 0f, null)

            centeredBitmap
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Printer] Could not center bitmap, returning original")
            source
        }
    }

    /**
     * Format BigDecimal for receipt display (2 decimal places).
     */
    private fun formatDecimal(value: java.math.BigDecimal): String {
        return value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
    }

    /**
     * Waiter tip entry for receipt printing
     */
    data class WaiterTipPrint(
        val name: String,
        val amount: String,
        val count: Int
    )

    data class StaffSalesPrint(
        val name: String,
        val totalSales: String,
        val totalOrders: Int,
        val totalTips: String
    )

    /**
     * Imprime el ticket de "Reporte de ventas" (Toast/Square POS style).
     *
     * ## Formato aprobado por el founder (3-sep-2026)
     *
     * Cada metodo de pago imprime sus TRES numeros y al final los tres totales, para
     * que nadie tenga que restar ni adivinar que incluye cada cifra:
     *
     * ```
     * ================================
     *     REPORTE DE VENTAS
     * ================================
     * Testarudo Cafe
     * 3 Sep 2026
     * (Hoy)
     *
     * Impreso: 3 Sep 2026, 19:20
     * --------------------------------
     *
     * RESUMEN DE VENTAS
     * Total Ordenes:            145
     * Ticket Promedio:      $139.12
     *
     * --------------------------------
     * DESGLOSE POR METODO DE PAGO
     *
     * Tarjeta de debito
     *   Venta                $8,966.50
     *   Propina                $804.65
     *   Total                $9,771.15
     * ...
     * --------------------------------
     * TOTAL VENTA           $20,172.75
     * TOTAL PROPINA          $1,433.65
     * TOTAL COBRADO         $21,606.40
     * ================================
     * ```
     *
     * El bloque del desglose lo arma [ReportPaymentBlock] (puro y con pruebas).
     *
     * @param periodLabel Etiqueta legible del periodo (ej. "Ultimos 7 dias")
     * @param dateRange Rango de fechas (ej. "12 Nov - 19 Nov 2024")
     * @param totalOrders Numero de ordenes del periodo
     * @param avgOrderValue Ticket promedio, ya formateado y SIN el signo de pesos
     * @param comparisonText Texto opcional de comparacion (ej. "Ventas: +12.5%")
     * @param venueName Nombre del negocio para el encabezado
     * @return Result.success si imprimio, Result.failure si la impresora no esta
     */
    fun printReport(
        periodLabel: String,
        dateRange: String,
        totalOrders: Int,
        avgOrderValue: String,
        /**
         * Renglones de [ReportPaymentBlock]: `lines` (el desglose por forma de pago de todo el negocio) o
         * `linesFiltradas` (solo los totales de las personas del filtro).
         */
        bloqueDePagos: List<String>,
        comparisonText: String? = null,
        venueName: String? = null,
        averageTipPercentage: String? = null,
        waiterTips: List<WaiterTipPrint>? = null,
        ratingsCount: Int? = null,
        staffSales: List<StaffSalesPrint>? = null,
        /** Nombres del filtro por mesero; vacio = reporte de todo el negocio. */
        filtradoPor: List<String> = emptyList()
    ): Result<Unit> {
        return synchronized(candado) { try {
            var falloNexgo: Throwable? = null
            val printerInstance = impresoraDePagos { falloNexgo = it } ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            Timber.i("🖨️ [Printer] Starting sales report print")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("    REPORTE DE VENTAS\n", null)
            printerInstance.printStr("================================\n", null)

            if (venueName != null) {
                printerInstance.printStr("$venueName\n", null)
            }

            printerInstance.printStr("$dateRange\n", null)
            printerInstance.printStr("($periodLabel)\n\n", null)

            // Uno por renglon: juntos no caben en 32 columnas y la impresora los corta sin avisar.
            if (filtradoPor.isNotEmpty()) {
                printerInstance.printStr("Filtrado por:\n", null)
                filtradoPor.forEach { printerInstance.printStr("  ${it.take(LINE_WIDTH - 2)}\n", null) }
                printerInstance.printStr("\n", null)
            }

            // Print timestamp
            val dateFormat = java.text.SimpleDateFormat("dd MMM yyyy, HH:mm", java.util.Locale("es", "ES")).apply { timeZone = venueTimeZone }
            val now = dateFormat.format(java.util.Date())
            printerInstance.printStr("Impreso: $now\n", null)
            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // SALES SUMMARY
            // ========================================
            // 🔴 "Total Productos" y "Productos/Orden" se RETIRARON (founder, 3-sep-2026):
            // `shifts-summary` no manda productos, asi que salian SIEMPRE en 0 y el
            // cliente no los quiere ni aqui ni en el corte.
            //
            // 🔴 Y los totales de dinero se movieron al final del DESGLOSE, donde el
            // founder los pidio, para que aparezcan UNA sola vez. Antes "Total Ventas"
            // salia aqui desde `shifts-summary` y el desglose se calculaba aparte: dos
            // cifras casi iguales con etiquetas casi iguales es justo como se fabrica un
            // "no cuadra".
            printerInstance.printStr("RESUMEN DE VENTAS\n", null)
            printerInstance.printStr(String.format("%-18s %12d\n", "Total Ordenes:", totalOrders), null)
            printerInstance.printStr(String.format("%-18s %12s\n", "Ticket Promedio:", "$$avgOrderValue"), null)
            printerInstance.printStr("\n", null)

            // ========================================
            // PAYMENT METHODS
            // ========================================
            // Todo el bloque lo arma `ReportPaymentBlock`, que es puro y SI se puede
            // probar sin una impresora enfrente. Aqui solo se imprime lo que devuelve.
            bloqueDePagos.forEach { line ->
                printerInstance.printStr(line + "\n", null)
            }

            // ========================================
            // COMPARISON (if enabled)
            // ========================================
            if (comparisonText != null && comparisonText.isNotBlank()) {
                printerInstance.printStr("--------------------------------\n", null)
                printerInstance.printStr("COMPARACION\n", null)
                printerInstance.printStr("(vs periodo anterior)\n\n", null)
                printerInstance.printStr("$comparisonText\n\n", null)
            }

            // ========================================
            // WAITER TIPS (optional)
            // ========================================
            if (!waiterTips.isNullOrEmpty()) {
                printerInstance.printStr("--------------------------------\n", null)
                printerInstance.printStr("PROPINAS POR MESERO\n\n", null)

                for (wt in waiterTips) {
                    // Truncate name to 14 chars max to fit line
                    val name = if (wt.name.length > 14) wt.name.take(13) + "." else wt.name
                    printerInstance.printStr(String.format("%-14s %9s (%d)\n", "$name:", "$${wt.amount}", wt.count), null)
                }

                if (averageTipPercentage != null) {
                    printerInstance.printStr(String.format("\n%-18s %10s%%\n", "Propina prom.:", averageTipPercentage), null)
                }
                printerInstance.printStr("\n", null)
            }

            // ========================================
            // RATINGS (optional)
            // ========================================
            if (ratingsCount != null && ratingsCount > 0) {
                printerInstance.printStr("--------------------------------\n", null)
                printerInstance.printStr("RESEÑAS\n\n", null)
                printerInstance.printStr(String.format("%-18s %12d\n\n", "Total reseñas:", ratingsCount), null)
            }

            // ========================================
            // STAFF SALES (optional)
            // ========================================
            if (!staffSales.isNullOrEmpty()) {
                printerInstance.printStr("--------------------------------\n", null)
                printerInstance.printStr("VENTAS POR USUARIO\n\n", null)

                for (ss in staffSales) {
                    val name = if (ss.name.length > 20) ss.name.take(19) + "." else ss.name
                    printerInstance.printStr("$name\n", null)
                    printerInstance.printStr(ReportPaymentBlock.dosColumnas("  Ventas: $${ss.totalSales}", "Ordenes: ${ss.totalOrders}") + "\n", null)
                    if (ss.totalTips != "0.00") {
                        printerInstance.printStr(String.format("  Propinas: %s\n", "$${ss.totalTips}"), null)
                    }
                }
                printerInstance.printStr("\n", null)
            }

            // ========================================
            // FOOTER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("Generado por Avoqado TPV\n", null)
            printerInstance.printStr("================================\n\n\n", null)

            // Send to printer
            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Sales report printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception(avisoDePagos(result, falloNexgo), falloNexgo))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print report")
            Result.failure(Exception("No se pudo imprimir. Intenta de nuevo.", e))
        } }
    }

    /**
     * Print a test receipt to verify printer functionality.
     *
     * @return Result.success if test print succeeded, Result.failure otherwise
     */
    fun printTest(): Result<Unit> {
        return synchronized(candado) { try {
            val printerInstance = printer ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            printerInstance.init()
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("   IMPRESIÓN DE PRUEBA\n", null)
            printerInstance.printStr("================================\n\n", null)
            printerInstance.printStr("Impresora PAX funcionando\n", null)
            printerInstance.printStr("correctamente.\n\n", null)
            printerInstance.printStr("Fecha: ${System.currentTimeMillis()}\n\n\n", null)

            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Test print successful")
                Result.success(Unit)
            } else {
                Result.failure(Exception("Test print failed with code: $result"))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Test print failed")
            Result.failure(e)
        } }
    }

    /**
     * Print a single historical period report
     *
     * Prints metrics for one historical period (day/week/month/quarter/year).
     * Used when printing periods individually (INDIVIDUAL mode).
     *
     * **Receipt format:**
     * - Header with venue name and period label
     * - Sales metrics (total sales, orders, products, averages)
     * - Period-over-period comparison (if enabled)
     * - Timestamp
     *
     * @param period Historical period to print
     * @param includeComparison Whether to print comparison metrics
     * @param venueId Venue ID for audit trail
     * @param venueName Optional venue name for header
     * @return Result.success if printed, Result.failure if error
     */
    fun printHistoricalPeriod(
        period: com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalPeriod,
        includeComparison: Boolean = true,
        venueId: String,
        venueName: String? = null
    ): Result<Unit> {
        return synchronized(candado) { try {
            var falloNexgo: Throwable? = null
            val printerInstance = impresoraDePagos { falloNexgo = it } ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            Timber.i("🖨️ [Printer] Printing historical period: ${period.label}")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("  REPORTE HISTORICO\n", null)
            printerInstance.printStr("================================\n", null)

            if (venueName != null) {
                printerInstance.printStr("$venueName\n", null)
            }

            printerInstance.printStr("\n${period.label}\n", null)
            printerInstance.printStr("${period.subtitle}\n\n", null)

            // Print timestamp
            val dateFormat = java.text.SimpleDateFormat("dd MMM yyyy, HH:mm", java.util.Locale("es", "ES")).apply { timeZone = venueTimeZone }
            val now = dateFormat.format(java.util.Date())
            printerInstance.printStr("Impreso: $now\n", null)
            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // METRICS
            // ========================================
            printerInstance.printStr("METRICAS\n", null)
            printerInstance.printStr("--------------------------------\n", null)

            // Total sales
            printerInstance.printStr("Ventas Totales:\n", null)
            printerInstance.printStr("  ${period.formatTotalSales()}\n", null)

            // Comparison for sales
            if (includeComparison && period.salesChange != null) {
                val salesChange = period.formatSalesChange()
                printerInstance.printStr("  $salesChange\n", null)
            }
            printerInstance.printStr("\n", null)

            // Total orders
            printerInstance.printStr("Ordenes:    ${period.totalOrders}\n", null)
            if (includeComparison && period.ordersChange != null) {
                val ordersChange = period.formatOrdersChange()
                printerInstance.printStr("  $ordersChange\n", null)
            }
            printerInstance.printStr("\n", null)

            // Total products
            printerInstance.printStr("Productos:  ${period.totalProducts}\n", null)
            printerInstance.printStr("\n", null)

            // Average order value
            printerInstance.printStr("Ticket Promedio:\n", null)
            printerInstance.printStr("  ${period.formatAverageOrderValue()}\n\n", null)

            printerInstance.printStr("--------------------------------\n\n\n", null)

            // Execute print
            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Historical period printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception(avisoDePagos(result, falloNexgo), falloNexgo))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print historical period")
            Result.failure(Exception("No se pudo imprimir. Intenta de nuevo.", e))
        } }
    }

    /**
     * Print multiple historical periods in batch
     *
     * Prints summary table of multiple periods in one receipt.
     * Used when printing periods in batch (BATCH mode).
     *
     * **Receipt format:**
     * - Header with venue name and date range
     * - Summary table (all periods in chronological order)
     * - Totals and averages across all periods
     * - Timestamp
     *
     * **Performance safeguards:**
     * - Max 20 periods per batch (memory safety)
     * - Truncates long labels to fit receipt width
     *
     * @param periods List of historical periods to print
     * @param includeComparisons Whether to print comparison metrics
     * @param venueId Venue ID for audit trail
     * @param venueName Optional venue name for header
     * @return Result.success if printed, Result.failure if error
     */
    fun printHistoricalReport(
        periods: List<com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalPeriod>,
        includeComparisons: Boolean = true,
        venueId: String,
        venueName: String? = null
    ): Result<Unit> {
        return synchronized(candado) { try {
            var falloNexgo: Throwable? = null
            val printerInstance = impresoraDePagos { falloNexgo = it } ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            if (periods.isEmpty()) {
                return Result.failure(Exception("No hay períodos para imprimir"))
            }

            Timber.i("🖨️ [Printer] Printing ${periods.size} historical periods in batch")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("  REPORTE HISTORICO\n", null)
            printerInstance.printStr("================================\n", null)

            if (venueName != null) {
                printerInstance.printStr("$venueName\n", null)
            }

            // Date range (first to last period)
            val firstPeriod = periods.first()
            val lastPeriod = periods.last()
            printerInstance.printStr("\n${firstPeriod.label} -\n${lastPeriod.label}\n", null)
            printerInstance.printStr("${periods.size} períodos\n\n", null)

            // Print timestamp
            val dateFormat = java.text.SimpleDateFormat("dd MMM yyyy, HH:mm", java.util.Locale("es", "ES")).apply { timeZone = venueTimeZone }
            val now = dateFormat.format(java.util.Date())
            printerInstance.printStr("Impreso: $now\n", null)
            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // PERIODS TABLE
            // ========================================
            printerInstance.printStr("PERIODOS\n", null)
            printerInstance.printStr("--------------------------------\n", null)

            periods.forEach { period ->
                // Truncate label if too long (receipt is 32 chars wide)
                val label = if (period.label.length > 18) {
                    period.label.take(15) + "..."
                } else {
                    period.label.padEnd(18)
                }

                // Format sales
                val sales = period.formatTotalSales().padStart(10)

                printerInstance.printStr("$label $sales\n", null)

                // Print comparison if enabled
                if (includeComparisons && period.salesChange != null) {
                    val change = period.formatSalesChange().padStart(28)
                    printerInstance.printStr("$change\n", null)
                }
            }

            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // TOTALS
            // ========================================
            printerInstance.printStr("TOTALES\n", null)
            printerInstance.printStr("--------------------------------\n", null)

            // Calculate totals across all periods
            val totalSales = periods.sumOf { it.totalSales }
            val totalOrders = periods.sumOf { it.totalOrders }
            val totalProducts = periods.sumOf { it.totalProducts }
            val avgOrderValue = if (totalOrders > 0) {
                totalSales.divide(
                    java.math.BigDecimal(totalOrders),
                    2,
                    java.math.RoundingMode.HALF_UP
                )
            } else {
                java.math.BigDecimal.ZERO
            }

            printerInstance.printStr("Ventas:    $$totalSales\n", null)
            printerInstance.printStr("Ordenes:   $totalOrders\n", null)
            printerInstance.printStr("Productos: $totalProducts\n", null)
            printerInstance.printStr("Ticket Promedio: $$avgOrderValue\n", null)

            printerInstance.printStr("\n--------------------------------\n\n\n", null)

            // Execute print
            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Historical report printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception(avisoDePagos(result, falloNexgo), falloNexgo))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print historical report")
            Result.failure(Exception("No se pudo imprimir. Intenta de nuevo.", e))
        } }
    }

    /**
     * hz:7a1c7b0b:D1: la impresora del ticket y del resumen de «Pagos», y la de Reportes (hz:3f3a16d1:D5). En la Nexgo espera y revisa el papel
     * ([AngelPaySdkGateway.imprimirCopia]); [alFallar] guarda la causa, que `start()` reduce a -1.
     */
    private fun impresoraDePagos(alFallar: (Throwable) -> Unit): ImpresoraTermica? =
        if (esHardwarePax) impresoraPax else ImpresoraAngelPay.paraEstaTerminal { ticket ->
            kotlinx.coroutines.runBlocking { angelPaySdkGateway.get().imprimirCopia(ticket) }.onFailure(alFallar)
        }

    /** hz:7a1c7b0b:D1: por qué no salió el papel de «Pagos» o de Reportes, como lo lee la CAJERA. */
    private fun avisoDePagos(codigo: Int, falloNexgo: Throwable?): String =
        falloNexgo?.let(::avisoDeLaCopia)
            ?: textoDeLaImpresora(codigo)?.let { "No salió el ticket. $it" }
            ?: "No se pudo imprimir. Intenta de nuevo."

    /**
     * Print a single payment from payment history
     *
     * Prints a compact receipt for one payment.
     * Used when printing payments individually (INDIVIDUAL mode).
     *
     * **Receipt format:**
     * - Header: "COMPROBANTE DE PAGO"
     * - Date and time
     * - Order number and table (if available)
     * - Payment method
     * - Amount breakdown (base + tip = total)
     * - Staff member
     * - Timestamp
     *
     * @param payment Payment to print
     * @param venueName Optional venue name for header
     * @return Result.success if printed, Result.failure if error
     */
    fun printPaymentHistoryReceipt(
        payment: com.jaac.avoqado_tpv.features.payments.domain.models.Payment,
        venueName: String? = null,
        // 🔴 El QR de facturación de la REIMPRESIÓN (Asana, 11-sep-2026). El ticket del cobro lo
        // lleva desde nov-2025; éste NUNCA lo tuvo, porque la liga del recibo no viaja en el
        // historial. Aditivo con default: una llamada vieja imprime exactamente lo de antes.
        receiptUrl: String? = null,
        autofacturaAvailable: Boolean = false,
    ): Result<Unit> {
        return synchronized(candado) { try {
            var falloNexgo: Throwable? = null
            val printerInstance = impresoraDePagos { falloNexgo = it } ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            Timber.i("🖨️ [Printer] Printing payment history receipt: ${payment.id}")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("    COMPROBANTE DE PAGO\n", null)
            printerInstance.printStr("================================\n", null)

            // hz:41d22374:D3 (Codex D3 r1 #2): la copia lleva el mismo encabezado fiscal que el ticket del cobro (razón social,
            // RFC y régimen guardados de ESTE negocio, D50). Sin datos fiscales sale como antes: sólo el nombre.
            val fiscal = secureStorage.datosFiscalesDelTicket(secureStorage.getVenueId())
            printVenueInfo(
                printerInstance = printerInstance,
                venueName = venueName,
                venueLegalName = fiscal.legalName,
                venueRfc = fiscal.rfc,
                venueRegimenFiscal = fiscal.regimenFiscal,
                venueAddress = null, venueCity = null, venueState = null, venueZipCode = null,
            )

            // Date & Time from payment
            val dateFormat = java.text.SimpleDateFormat("dd/MM/yyyy  HH:mm:ss", java.util.Locale("es", "MX")).apply { timeZone = venueTimeZone }
            val paymentDate = java.util.Date.from(payment.createdAt)
            printerInstance.printStr("\nFecha: ${dateFormat.format(paymentDate)}\n\n", null)

            // ========================================
            // ORDER INFO
            // ========================================
            if (!payment.orderNumber.isNullOrBlank()) {
                printerInstance.printStr("Folio: ${OrderNumberFormatter.display(payment.orderNumber)}\n", null)
            }
            if (!payment.tableName.isNullOrBlank()) {
                printerInstance.printStr("Mesa: ${payment.tableName}\n", null)
            }
            printerInstance.printStr("\n", null)

            // ========================================
            // PAYMENT METHOD
            // ========================================
            printerInstance.printStr("Método: ${payment.getMethodLabel()}\n", null)
            printerInstance.printStr("--------------------------------\n", null)

            // ========================================
            // AMOUNTS
            // ========================================
            printerInstance.printStr(String.format("%-18s %12s\n", "Monto:", "${payment.formatAmount()} MXN"), null)

            if (payment.tipAmount > java.math.BigDecimal.ZERO) {
                printerInstance.printStr(String.format("%-18s %12s\n", "Propina:", "${payment.formatTipAmount()} MXN"), null)
            }

            printerInstance.printStr("================================\n", null)
            printerInstance.printStr(String.format("%-18s %12s\n", "TOTAL:", "${payment.formatTotalAmount()} MXN"), null)
            printerInstance.printStr("================================\n\n", null)

            // ========================================
            // STAFF
            // ========================================
            if (payment.processedBy != null) {
                printerInstance.printStr("Procesado por: ${payment.processedBy.getFullName()}\n", null)
            }

            printerInstance.printStr("\n", null)

            // ========================================
            // QR DEL RECIBO DIGITAL (facturación)
            // ========================================
            // 🔴 Lo que faltaba: el ticket del cobro lleva QR y éste no, así que el MISMO ticket
            // salía distinto según se imprimiera al cobrar o al reimprimir. Mismo helper que los
            // otros dos tickets — la leyenda sólo sale si el QR salió.
            imprimirQrDelRecibo(printerInstance, receiptUrl, autofacturaAvailable)

            // hz:41d22374:D2: la reimpresión lleva el mismo pie que el ticket del cobro (la política de cambios sirve justo ahí).
            printerInstance.printStr("================================\n", null)
            // El historial es de la sesión de esta terminal: sus textos son los del negocio en que está (los de HOY: el ticket
            // no guarda el texto con que salió la venta).
            // Una devolución no lleva la política de cambios (Codex r2 #2): sale como antes, sólo con su separador.
            if (!payment.isRefund) imprimirTextosDelPie(printerInstance, secureStorage.textosDelPie(secureStorage.getVenueId()))
            printerInstance.printStr("\n\n", null)

            // Execute print
            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Payment history receipt printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception(avisoDePagos(result, falloNexgo), falloNexgo))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print payment history receipt")
            Result.failure(Exception("No se pudo imprimir. Intenta de nuevo.", e))
        } }
    }

    /**
     * Print summary of multiple payments
     *
     * Prints a consolidated summary of multiple payments in one receipt.
     * Used when printing payments in batch (SUMMARY mode).
     *
     * **Receipt format:**
     * - Header: "RESUMEN DE PAGOS"
     * - Date range and count
     * - Payments table (date, method, amount)
     * - Totals by payment method
     * - Grand total
     * - Timestamp
     *
     * **Performance safeguards:**
     * - Max 20 payments per batch (memory safety)
     *
     * @param payments List of payments to print
     * @param dateRangeLabel Date range label (e.g., "Últimos 7 días")
     * @param venueName Optional venue name for header
     * @return Result.success if printed, Result.failure if error
     */
    fun printPaymentsSummary(
        payments: List<com.jaac.avoqado_tpv.features.payments.domain.models.Payment>,
        dateRangeLabel: String,
        venueName: String? = null
    ): Result<Unit> {
        return synchronized(candado) { try {
            var falloNexgo: Throwable? = null
            val printerInstance = impresoraDePagos { falloNexgo = it } ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            if (payments.isEmpty()) {
                return Result.failure(Exception("No hay pagos para imprimir"))
            }

            Timber.i("🖨️ [Printer] Printing ${payments.size} payments summary")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("   RESUMEN DE PAGOS\n", null)
            printerInstance.printStr("================================\n", null)

            if (venueName != null) {
                printerInstance.printStr("$venueName\n", null)
            }

            printerInstance.printStr("\nPeríodo: $dateRangeLabel\n", null)
            printerInstance.printStr("Pagos seleccionados: ${payments.size}\n\n", null)

            // Print timestamp
            val dateFormat = java.text.SimpleDateFormat("dd MMM yyyy, HH:mm", java.util.Locale("es", "ES")).apply { timeZone = venueTimeZone }
            val now = dateFormat.format(java.util.Date())
            printerInstance.printStr("Impreso: $now\n", null)
            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // PAYMENTS TABLE
            // ========================================
            val paymentDateFormat = java.text.SimpleDateFormat("dd MMM HH:mm", java.util.Locale("es", "ES")).apply { timeZone = venueTimeZone }

            payments.sortedByDescending { it.createdAt }.forEach { payment ->
                val date = paymentDateFormat.format(java.util.Date.from(payment.createdAt))
                val method = when (payment.method) {
                    com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.CASH -> "Efect"
                    com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.CARD -> "Tarjt"
                    com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.VOUCHER -> "Vouch"
                    com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.OTHER -> "Otro"
                }
                val amount = payment.formatTotalAmount()

                // Format: "15 Ene 14:30  Tarjt  $150.50"
                printerInstance.printStr("$date  $method  $amount\n", null)
            }

            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // TOTALS BY METHOD
            // ========================================
            printerInstance.printStr("TOTALES:\n", null)

            // Calculate totals by method
            val cashPayments = payments.filter { it.method == com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.CASH }
            val cardPayments = payments.filter { it.method == com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.CARD }
            val voucherPayments = payments.filter { it.method == com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.VOUCHER }
            val otherPayments = payments.filter { it.method == com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.OTHER }

            val cashTotal = cashPayments.sumOf { it.totalAmount }
            val cardTotal = cardPayments.sumOf { it.totalAmount }
            val voucherTotal = voucherPayments.sumOf { it.totalAmount }
            val otherTotal = otherPayments.sumOf { it.totalAmount }

            if (cashPayments.isNotEmpty()) {
                printerInstance.printStr(String.format("%-12s $%8s  (%d)\n", "Efectivo:", cashTotal.setScale(2, java.math.RoundingMode.HALF_UP), cashPayments.size), null)
            }
            if (cardPayments.isNotEmpty()) {
                printerInstance.printStr(String.format("%-12s $%8s  (%d)\n", "Tarjeta:", cardTotal.setScale(2, java.math.RoundingMode.HALF_UP), cardPayments.size), null)
            }
            if (voucherPayments.isNotEmpty()) {
                printerInstance.printStr(String.format("%-12s $%8s  (%d)\n", "Vale:", voucherTotal.setScale(2, java.math.RoundingMode.HALF_UP), voucherPayments.size), null)
            }
            if (otherPayments.isNotEmpty()) {
                printerInstance.printStr(String.format("%-12s $%8s  (%d)\n", "Otro:", otherTotal.setScale(2, java.math.RoundingMode.HALF_UP), otherPayments.size), null)
            }

            printerInstance.printStr("--------------------------------\n", null)

            // Grand total
            val grandTotal = payments.sumOf { it.totalAmount }
            printerInstance.printStr(String.format("%-12s $%8s  (%d pagos)\n\n", "TOTAL:", grandTotal.setScale(2, java.math.RoundingMode.HALF_UP), payments.size), null)

            // ========================================
            // FOOTER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("Generado por Avoqado TPV\n", null)
            printerInstance.printStr("================================\n\n\n", null)

            // Execute print
            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Payments summary printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception(avisoDePagos(result, falloNexgo), falloNexgo))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print payments summary")
            Result.failure(Exception("No se pudo imprimir. Intenta de nuevo.", e))
        } }
    }

    /**
     * Print kitchen ticket (comanda) for food preparation.
     *
     * **Purpose:** Informative ticket for kitchen staff - NO prices, NO payment info.
     * Focus on products, modifiers, and special instructions.
     *
     * **Ticket Layout:**
     * ```
     * ================================
     *       COMANDA DE COCINA
     * ================================
     * Orden #ORD-123
     * Mesa: Mesa 5
     *
     * Fecha: 15/01/2025  14:30:22
     * --------------------------------
     *
     * 3x Pizza Margherita
     *    • Extra queso
     *    • Sin cebolla
     *    > Bien cocida
     *
     * 2x Hamburguesa Clásica
     *    • Papas grandes
     *    > Sin pepinillos
     *
     * --------------------------------
     * Enviada por: Juan Pérez
     * ================================
     * ```
     *
     * @param orderNumber Order number for identification
     * @param tableName Optional table name (e.g., "Mesa 5")
     * @param orderItems List of order items with modifiers and notes
     * @param staffName Optional staff name who sent the ticket
     * @param cliente 🧾 Tienda híbrida: a quién se le entrega («Para: Ana»); null = no se imprime
     * @param notaDelPedido 🧾 Tienda híbrida: la nota del pedido entero («Nota: sin azúcar»); null = no se imprime
     * @param posibleRepetida 🧾 Ruling 9: el reclamo se concedió sobre otro que venció sin confirmarse; arriba sale «POSIBLE REPETIDA»
     * @param sigueVigente 🧾 D661 · Ruling 50 (enmendado): se pregunta justo antes de ARRANCAR la impresora (`start()`), con todo dictado
     *   y la impresora en mano; `false` = no arranca, el dictado se tira y regresa [ComandaNoEmpezada]. null = sin condición, como siempre.
     * @return Result.success if printed, Result.failure if error
     */
    fun printKitchenTicket(
        orderNumber: String?,
        tableName: String? = null,
        orderItems: List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>,
        staffName: String? = null,
        cliente: String? = null,
        notaDelPedido: String? = null,
        esComandaDeFolio: Boolean = false,
        posibleRepetida: Boolean = false,
        sigueVigente: (() -> Boolean)? = null,
    ): Result<Unit> {
        return synchronized(candado) { try {
            // 🧾 D661 · Ruling 107: en la Nexgo la pregunta decisiva va DENTRO del gateway, justo antes de `startPrint`, ya preparada la
            // impresora y cargados los renglones (la de abajo, antes de `start()`, no cubre esa espera).
            var noEmpezo = false
            // Sólo la comanda automática acredita papel; las reimpresiones conservan las guardas del SDK.
            val printerInstance = (if (!esHardwarePax && esComandaDeFolio) {
                ImpresoraAngelPay.paraEstaTerminal { ticket ->
                    kotlinx.coroutines.runBlocking {
                        angelPaySdkGateway.get().printTicket(ticket, sigueVigente = { sigueVigente?.invoke() != false })
                    }.also { noEmpezo = it.exceptionOrNull() is ImpresionNoEmpezada }
                }
            } else printer) ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            if (orderItems.isEmpty()) {
                return Result.failure(Exception("No hay productos para imprimir"))
            }

            Timber.i("🖨️ [Printer] Printing kitchen ticket for order: $orderNumber")

            // Reset printer state
            printerInstance.init()

            // 🧾 Ruling 9: la comanda pudo haber salido ya en otra caja (su reclamo venció sin confirmarse). Lo primero que lee la cocina.
            if (posibleRepetida) {
                printerInstance.printStr("********************************\n", null)
                printerInstance.printStr("    *** POSIBLE REPETIDA ***\n", null)
                printerInstance.printStr("      revisa si ya salió\n", null)
                printerInstance.printStr("********************************\n", null)
            }

            // ========================================
            // HEADER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("     COMANDA DE COCINA\n", null)
            printerInstance.printStr("================================\n", null)

            // Order number (prominent)
            if (!orderNumber.isNullOrBlank()) {
                printerInstance.printStr("Folio: $orderNumber\n", null)
            }

            // Table name (if available)
            if (!tableName.isNullOrBlank()) {
                printerInstance.printStr("Mesa: $tableName\n", null)
            }

            if (!cliente.isNullOrBlank()) {
                printerInstance.printStr("Para: $cliente\n", null)
            }

            printerInstance.printStr("\n", null)

            // Timestamp
            val dateFormat = java.text.SimpleDateFormat("dd/MM/yyyy  HH:mm:ss", java.util.Locale("es", "MX")).apply { timeZone = venueTimeZone }
            val currentDateTime = dateFormat.format(java.util.Date())
            printerInstance.printStr("Fecha: $currentDateTime\n", null)
            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // ORDER ITEMS (No prices - kitchen doesn't need them)
            // ========================================
            orderItems.forEach { item ->
                // Product line: "3x Pizza Margherita"
                printerInstance.printStr("${item.quantity}x ${item.productName}\n", null)

                // Modifiers (if any) - indented with bullet
                if (item.modifiers.isNotEmpty()) {
                    item.modifiers.forEach { modifier ->
                        printerInstance.printStr("   • ${modifier.name}\n", null)
                    }
                }

                // Notes/special instructions (if any) - indented with arrow
                if (!item.notes.isNullOrBlank()) {
                    printerInstance.printStr("   > ${item.notes}\n", null)
                }

                // Blank line between items for readability
                printerInstance.printStr("\n", null)
            }

            // ========================================
            // FOOTER
            // ========================================
            printerInstance.printStr("--------------------------------\n", null)

            if (!notaDelPedido.isNullOrBlank()) {
                printerInstance.printStr("Nota: $notaDelPedido\n", null)
            }

            if (!staffName.isNullOrBlank()) {
                printerInstance.printStr("Enviada por: $staffName\n", null)
            }

            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("\n\n\n", null) // Feed paper

            // 🧾 D661 · Ruling 50 (enmendado): todo lo de arriba pudo esperar (otra impresión tenía la impresora; en la Nexgo `printStr`
            // sólo junta texto). Justo antes de ARRANCAR se pregunta si todavía toca: si no, no arranca y el dictado se tira (el
            // `init()` del siguiente papel lo borra; en la Nexgo era de este ticket).
            if (sigueVigente?.invoke() == false) return Result.failure(ComandaNoEmpezada())

            // Execute print
            val result = printerInstance.start()
            if (noEmpezo) return Result.failure(ComandaNoEmpezada())

            if (result == 0) {
                Timber.i("✅ [Printer] Kitchen ticket printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception(textoDeLaImpresora(result) ?: "Error al imprimir comanda (código: $result)"))  // D19
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print kitchen ticket")
            Result.failure(e)
        } }
    }

    /**
     * Print simplified kiosk receipt for self-service customers.
     *
     * **Purpose:** Simple receipt for kiosk customers - shows order number, QR code, and totals.
     * More compact than full staff receipt since kiosk customers don't need detailed card info.
     *
     * **Ticket Layout:**
     * ```
     * ================================
     *       RECIBO DE COMPRA
     * ================================
     * Orden #ORD-123
     *
     * Fecha: 15/01/2025  14:30:22
     * --------------------------------
     *
     * Subtotal:        $480.00 MXN
     * Propina:          $50.00 MXN
     * ================================
     * TOTAL:           $530.00 MXN
     * ================================
     *
     *        [QR CODE]
     *
     * Escanea para recibo digital
     * ================================
     *    Gracias por tu compra
     * ================================
     *   AVOQADO TPV vX.X.X
     * ```
     *
     * @param orderNumber Order number for display
     * @param receiptUrl URL of digital receipt (for QR code)
     * @param amount Total payment amount (formatted, e.g. "530.00")
     * @param tipAmount Tip amount (formatted, e.g. "50.00")
     * @param venueName Venue name (header)
     * @param venueLogoUrl Venue logo URL (fallback to Avoqado)
     * @param venueLegalName Venue legal name (razon social)
     * @param venueRfc Venue RFC
     * @param venueAddress Venue address
     * @param venueCity Venue city
     * @param venueState Venue state
     * @param venueZipCode Venue zip code
     * @return Result.success if printed, Result.failure if error
     */
    fun printKioskReceipt(
        orderNumber: String,
        receiptUrl: String?,
        amount: String,
        tipAmount: String? = null,
        venueName: String? = null,
        venueLogoUrl: String? = null,
        venueLegalName: String? = null,
        venueRfc: String? = null,
        venueRegimenFiscal: String? = null, // hz:41d22374:D3: debajo del RFC
        venueAddress: String? = null,
        venueCity: String? = null,
        venueState: String? = null,
        venueZipCode: String? = null,
        autofacturaAvailable: Boolean = false,  // 🧾 Backend flag: same QR, caption mentions autofactura
    ): Result<Unit> {
        return synchronized(candado) { try {
            val printerInstance = printer ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            Timber.i("🖨️ [Printer] Printing kiosk receipt for order: $orderNumber")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER - Venue logo + info
            // ========================================
            printLogo(printerInstance, venueLogoUrl)
            printVenueInfo(
                printerInstance = printerInstance,
                venueName = venueName,
                venueLegalName = venueLegalName,
                venueRfc = venueRfc,
                venueRegimenFiscal = venueRegimenFiscal,
                venueAddress = venueAddress,
                venueCity = venueCity,
                venueState = venueState,
                venueZipCode = venueZipCode
            )

            printerInstance.printStr("      Ticket de venta\n\n", null)
            printerInstance.printStr("================================\n\n", null)

            // Order number
            if (orderNumber.isNotBlank()) {
                printerInstance.printStr("Folio: $orderNumber\n\n", null)
            }

            // Timestamp
            val dateFormat = java.text.SimpleDateFormat("dd/MM/yyyy  HH:mm:ss", java.util.Locale("es", "MX")).apply { timeZone = venueTimeZone }
            val currentDateTime = dateFormat.format(java.util.Date())
            printerInstance.printStr("Fecha: $currentDateTime\n", null)
            printerInstance.printStr("--------------------------------\n\n", null)

            // ========================================
            // AMOUNTS
            // ========================================
            val amountValue = amount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
            val tipValue = tipAmount?.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
            val subtotal = amountValue - tipValue

            // Only show subtotal if there's a tip
            if (tipValue > java.math.BigDecimal.ZERO) {
                printerInstance.printStr("Subtotal:       \$${subtotal.setScale(2, java.math.RoundingMode.HALF_UP)} MXN\n", null)
                printerInstance.printStr("Propina:        \$${tipValue.setScale(2, java.math.RoundingMode.HALF_UP)} MXN\n", null)
            }

            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("TOTAL:          \$${amountValue.setScale(2, java.math.RoundingMode.HALF_UP)} MXN\n", null)
            printerInstance.printStr("================================\n\n", null)

            // ========================================
            // QR CODE (if receipt URL available)
            // ========================================
            imprimirQrDelRecibo(printerInstance, receiptUrl, autofacturaAvailable)

            // ========================================
            // FOOTER
            // ========================================
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("   Gracias por tu compra\n", null)
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("${centerText("AVOQADO TPV v${BuildConfig.VERSION_NAME}")}\n", null)
            printerInstance.printStr("\n\n\n", null) // Feed paper

            // Execute print
            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Kiosk receipt printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception("Error al imprimir ticket (código: $result)"))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print kiosk receipt")
            Result.failure(e)
        } }
    }

    /**
     * 🥝 KIOSK CASH: Print cash confirmation receipt for staff
     *
     * Prints a receipt showing the amount the customer owes in cash.
     * Staff uses this receipt to verify they received the correct amount.
     *
     * **Receipt Layout:**
     * ```
     * ================================
     *    PAGO EN EFECTIVO
     * ================================
     *
     * Orden #123456
     * Fecha: 12/01/2026  14:30:00
     *
     * ================================
     *   MONTO A COBRAR:
     *      $150.00 MXN
     * ================================
     *
     * Propina: $15.00 MXN
     *
     * ENTREGUE ESTE RECIBO AL
     * EMPLEADO JUNTO CON EL DINERO
     *
     * ================================
     * ```
     *
     * @param totalAmount Total amount to collect (formatted, e.g. "150.00")
     * @param tipAmount Optional tip amount (formatted)
     * @param orderNumber Optional order number for reference
     * @return Result.success if printed, Result.failure if error
     */
    fun printCashConfirmationReceipt(
        totalAmount: String,
        tipAmount: String? = null,
        orderNumber: String? = null
    ): Result<Unit> {
        return synchronized(candado) { try {
            val printerInstance = printer ?: return Result.failure(
                Exception(motivoSinImpresora)
            )

            Timber.i("🖨️ [Printer] Printing kiosk cash confirmation receipt")

            // Reset printer state
            printerInstance.init()

            // ========================================
            // HEADER - Cash Payment Notice
            // ========================================
            printerInstance.printStr("\n", null)
            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("     PAGO EN EFECTIVO\n", null)
            printerInstance.printStr("================================\n\n", null)

            // Order number (if available)
            if (!orderNumber.isNullOrBlank()) {
                // Show only last 6 digits if order number is long
                val displayOrderNumber = if (orderNumber.length > 6) {
                    orderNumber.takeLast(6)
                } else {
                    orderNumber
                }
                printerInstance.printStr("Folio: $displayOrderNumber\n", null)
            }

            // Timestamp
            val dateFormat = java.text.SimpleDateFormat("dd/MM/yyyy  HH:mm:ss", java.util.Locale("es", "MX")).apply { timeZone = venueTimeZone }
            val currentDateTime = dateFormat.format(java.util.Date())
            printerInstance.printStr("Fecha: $currentDateTime\n\n", null)

            // ========================================
            // AMOUNT TO COLLECT (Large & Bold)
            // ========================================
            val amountValue = totalAmount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
            val tipValue = tipAmount?.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO

            printerInstance.printStr("================================\n", null)
            printerInstance.printStr("    MONTO A COBRAR:\n", null)
            printerInstance.printStr("\n", null)
            printerInstance.printStr("    \$${amountValue.setScale(2, java.math.RoundingMode.HALF_UP)} MXN\n", null)
            printerInstance.printStr("\n", null)
            printerInstance.printStr("================================\n\n", null)

            // Show tip if present
            if (tipValue > java.math.BigDecimal.ZERO) {
                printerInstance.printStr("Propina incluida: \$${tipValue.setScale(2, java.math.RoundingMode.HALF_UP)} MXN\n\n", null)
            }

            // ========================================
            // INSTRUCTIONS FOR CUSTOMER
            // ========================================
            printerInstance.printStr("--------------------------------\n", null)
            printerInstance.printStr("  ENTREGUE ESTE RECIBO AL\n", null)
            printerInstance.printStr(" EMPLEADO JUNTO CON EL DINERO\n", null)
            printerInstance.printStr("--------------------------------\n", null)
            printerInstance.printStr("\n\n\n", null) // Feed paper

            // Execute print
            val result = printerInstance.start()

            if (result == 0) {
                Timber.i("✅ [Printer] Cash confirmation receipt printed successfully")
                Result.success(Unit)
            } else {
                Timber.e("❌ [Printer] Print failed with code: $result")
                Result.failure(Exception("Error al imprimir ticket (código: $result)"))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to print cash confirmation receipt")
            Result.failure(e)
        } }
    }

    /**
     * Check if printer is available and ready.
     *
     * @return true if printer is available, false otherwise
     */
    fun isPrinterAvailable(): Boolean {
        return printer != null
    }

    /**
     * Get printer status message for UI display.
     *
     * @return Status message describing printer availability
     */
    fun getPrinterStatus(): String {
        return when {
            esHardwarePax && dal == null -> "SDK no disponible"
            printer == null -> "Impresora no disponible"
            else -> "Impresora lista"
        }
    }

    /**
     * 🖨️ Check detailed printer status including paper level.
     *
     * PAX IPrinter.getStatus() return codes (NeptuneLite 4.10, doc oficial):
     * - 0: lista · 1: ocupada · 2: sin papel · 3: datos mal formados · 4: falla de la impresora
     * - 8: sobrecalentada · 9: voltaje bajo · -5: tapa abierta (sólo E500, E800, SK600, SK800)
     *
     * D19 (hz:b0c28cec:D19): la A910S contesta 2 también con la TAPA abierta (medido el 4-dic): el texto dice las dos cosas.
     * Antes 4/8/9 tenían los nombres cruzados y el 8 («Papel bajo») dejaba imprimir con la impresora sobrecalentada.
     *
     * @return PrinterStatusResult with status code and human-readable message
     */
    fun checkPrinterStatus(): PrinterStatusResult = synchronized(candado) {
        // R86: con el candado, una revisión durante otra impresión ESPERA a que termine (y dice «lista») en vez de «Impresora
        // ocupada». Bloquea el hilo: se llama fuera de Main.
        val printerInstance = printer
        if (printerInstance == null) {
            return@synchronized PrinterStatusResult(
                code = -1,
                isReady = false,
                hasPaper = false,
                message = "Impresora no disponible"
            )
        }

        try {
            val statusCode = printerInstance.getStatus()
            Timber.d("🖨️ [Printer] Status code: $statusCode")

            // D19: sólo 0 está lista y sólo 2 es papel (o tapa, en la A910S); cada código dice lo suyo.
            PrinterStatusResult(
                code = statusCode,
                isReady = statusCode == 0,
                hasPaper = statusCode != 2,
                message = textoDeLaImpresora(statusCode) ?: "Error desconocido ($statusCode)"
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ [Printer] Failed to get status")
            PrinterStatusResult(
                code = -1,
                isReady = false,
                hasPaper = false,
                message = "Error al verificar: ${e.message}"
            )
        }
    }

    /**
     * Quick check if printer has paper and is ready to print.
     *
     * @return true if printer is ready and has paper, false otherwise
     */
    fun canPrint(): Boolean {
        val status = checkPrinterStatus()
        return status.isReady && status.hasPaper
    }
}

/**
 * D661 (Ruling 69 b): como `lazy`, pero un arranque fallido (null) no se guarda: se vuelve a intentar, a lo más una vez cada
 * [cadaMs] según [reloj] (monótono).
 */
internal fun <T : Any> lazyQueReintenta(
    cadaMs: Long = REINTENTO_DE_ARRANQUE_MS,
    reloj: () -> Long = SystemClock::elapsedRealtime,
    crear: () -> T?,
): Lazy<T?> = object : Lazy<T?> {
    @Volatile private var listo: T? = null
    /** Cuándo falló el último intento (reloj monótono); null = nunca se ha intentado. */
    private var fallidoEn: Long? = null
    override val value: T?
        get() = listo ?: synchronized(this) {
            listo ?: run {
                val ahora = reloj()
                val antes = fallidoEn
                if (antes != null && ahora - antes < cadaMs) null else crear().also { if (it != null) listo = it else fallidoEn = ahora }
            }
        }
    override fun isInitialized(): Boolean = listo != null
}

/** D661 (Ruling 69 b): cada cuánto se vuelve a intentar arrancar la impresora que falló. */
internal const val REINTENTO_DE_ARRANQUE_MS = 30_000L

/** D661 · Ruling 50: quien pidió la comanda dijo, ya con la impresora libre, que ya no tocaba (su reclamo envejeció esperándola). */
class ComandaNoEmpezada : Exception("La comanda no se empezó: su reclamo envejeció esperando la impresora")

/**
 * D19 (hz:b0c28cec:D19): lo que la CAJERA lee por cada código de `IPrinter.getStatus()` / `start()` (NeptuneLite 4.10, doc
 * oficial). La A910S contesta 2 también con la TAPA abierta (medido el 4-dic): por eso el 2 dice papel y tapa. El -5 (tapa) sólo
 * lo dan E500, E800, SK600 y SK800. null = código sin texto propio.
 */
internal fun textoDeLaImpresora(codigo: Int): String? = when (codigo) {
    0 -> "Impresora lista"
    1 -> "Impresora ocupada"
    2 -> "Revisa que la impresora tenga papel y que la tapa esté bien cerrada."
    3 -> "Error de formato"
    4 -> "La impresora tiene una falla."
    8 -> "La impresora está muy caliente: espera un momento."
    9 -> "Batería baja para imprimir: conecta el cargador."
    -5 -> "La tapa de la impresora está abierta: ciérrala."
    else -> null
}

/**
 * Result of printer status check.
 */
data class PrinterStatusResult(
    val code: Int,
    val isReady: Boolean,
    val hasPaper: Boolean,
    val isPaperLow: Boolean = false,
    val message: String
)
