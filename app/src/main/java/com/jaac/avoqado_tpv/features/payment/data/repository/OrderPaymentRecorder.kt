package com.jaac.avoqado_tpv.features.payment.data.repository

import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorCode
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorMessage
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.OrderPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject

/**
 * Implementación de PaymentRecorder para pagos de órdenes existentes.
 *
 * **Endpoint:** POST /tpv/venues/{venueId}/orders/{orderId}
 *
 * **⚠️ NOTA IMPORTANTE:**
 * Esta clase NO se usa todavía porque no hay feature de "create order" implementada.
 * El código está completo y listo para cuando se implemente.
 *
 * **Responsabilidades:**
 * 1. Validar que el contexto sea OrderPayment
 * 2. Convertir domain models a DTOs
 * 3. Llamar backend API con orderId en URL path
 * 4. Mapear response DTO a domain model
 * 5. Manejar errores específicos de orders (409 Conflict, etc.)
 *
 * **Diferencias vs FastPaymentRecorder:**
 * - Endpoint: /orders/{orderId} (NO /fast)
 * - Request incluye: venueId, paidProductsId
 * - Backend NO crea orden virtual (orden ya existe)
 * - Backend actualiza order.paymentStatus
 * - Backend deduce inventory si orden queda PAID
 *
 * **Cuándo se usará:**
 * Cuando el usuario:
 * 1. Crea una orden con productos
 * 2. La orden se guarda en backend (POST /orders)
 * 3. Procesa el pago para esa orden
 * 4. Este recorder vincula el pago a la orden existente
 *
 * **Ejemplo de uso futuro:**
 * ```kotlin
 * // 1. Usuario crea orden
 * val order = createOrder(items = listOf(burger, fries))
 *
 * // 2. Usuario paga
 * val context = PaymentContext.OrderPayment(
 *     venueId = "venue_123",
 *     staffId = "staff_456",
 *     orderId = order.id, // ← Orden ya existe
 *     amount = order.total,
 *     tip = selectedTip
 * )
 *
 * val result = orderPaymentRecorder.recordPayment(
 *     context = context,
 *     cardDetails = CardDetails(...),
 *     authorizationNumber = "502511",
 *     referenceNumber = "000000188231"
 * )
 * ```
 */
class OrderPaymentRecorder @Inject constructor(
    private val apiService: PaymentApiService,
    private val shiftReplayGate: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftReplayGate? = null,
    private val libreta: PaymentAttemptLedger? = null,
) : PaymentRecorder {

    override suspend fun recordPayment(
        context: PaymentContext,
        cardDetails: CardDetails,
        authorizationNumber: String,
        referenceNumber: String,
    ): Result<PaymentReceipt> = withContext(Dispatchers.IO) {
        try {
            // 1. Validar que sea OrderPayment o AngelPayPayment (with orderId)
            require(context is PaymentContext.OrderPayment ||
                (context is PaymentContext.AngelPayPayment && context.orderId != null)) {
                "OrderPaymentRecorder only handles OrderPayment/AngelPayPayment(with orderId) context, got: ${context::class.simpleName}"
            }

            // Extract orderId based on context type
            val orderId = when (context) {
                is PaymentContext.OrderPayment -> context.orderId
                is PaymentContext.AngelPayPayment -> context.orderId!!
                else -> error("Unexpected context type")
            }

            Timber.i("🚀 RECORDING ORDER PAYMENT | venueId=${context.venueId} | orderId=$orderId | processor=${context::class.simpleName}")

            // 2. Construir request DTO
            val request = when (context) {
                is PaymentContext.OrderPayment -> {
                    Timber.i("   splitType: ${context.splitType} | paidProductIds: ${context.paidProductIds}")
                    buildOrderPaymentRequest(context, cardDetails, authorizationNumber, referenceNumber)
                }
                is PaymentContext.AngelPayPayment -> {
                    Timber.d("🔶 [AngelPay] Building order payment request from AngelPayPayment context")
                    buildAngelPayOrderPaymentRequest(context, cardDetails, authorizationNumber, referenceNumber)
                }
                else -> error("Unexpected context type")
            }.copy(
                // Lo que manda la tablet no lo revisó esta terminal.
                versionVista = context.idempotencyKey?.let { libreta?.versionVista(it, orderId.takeIf { context.terminalPaymentRequestId == null }) },
            ).normalizedCashMerchantAccount()

            Timber.d("📤 OrderPaymentRequest: amount=${request.amount}cents, tip=${request.tip}cents, method=${request.method}, splitType=${request.splitType}, hasMerchant=${!request.merchantAccountId.isNullOrBlank()}")

            val resolvedShift = if (context.shiftMembership == "MANAGED")
                (shiftReplayGate ?: throw com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException()).reference(context, referenceNumber)
            else context.shiftId
            val wireRequest = if (context.shiftMembership == "MANAGED") request.copy(shiftIdDeLaVenta = resolvedShift, isOfflineReplay = true) else request

            // 3. Llamar al backend (diferente endpoint que fast payment)
            val response = apiService.recordOrderPayment(
                venueId = context.venueId,
                orderId = orderId,
                request = wireRequest
            )

            // Un cambio de usuario durante el envío no debe ocultar el 426. No hay pago que confirmar.
            if (response.code() != 426 && context.shiftMembership == "MANAGED") shiftReplayGate!!.reference(context, referenceNumber)

            // 4. Procesar response (idéntico a FastPaymentRecorder)
            when {
                response.isSuccessful && response.body() != null -> {
                    val body = response.body()!!
                    // 🔴 Mismo blindaje que FastPaymentRecorder: `digitalReceipt` puede venir
                    // null y leerlo directo tiraba NPE → reintento infinito de un cobro ya hecho.
                    val digitalReceipt = body.data.digitalReceipt
                    if (digitalReceipt == null) {
                        Timber.w(
                            "⚠️ Order payment registrado SIN recibo digital | paymentId=${body.data.id} | " +
                                    "el cobro está guardado; sólo no habrá QR. NO se reintenta."
                        )
                    }
                    val receipt = PaymentReceipt(
                        paymentId = body.data.id,
                        receiptUrl = digitalReceipt?.receiptUrl.orEmpty(),
                        accessKey = digitalReceipt?.accessKey.orEmpty(),
                        amount = body.data.amount,
                        tipAmount = body.data.tipAmount,
                        autofacturaAvailable = digitalReceipt?.autofacturaAvailable ?: false,
                        descuentos = digitalReceipt?.descuentosConNombre(),
                        cargo = digitalReceipt?.serviceCharge,
                        serverStatus = body.data.status,
                        reconciliationKind = body.data.reconciliationKind,
                        winnerPaymentId = body.data.winnerPaymentId,
                        serverRecordedVia = body.data.registradoVia,
                        solicitudLigada = body.data.terminalPaymentRequestId?.takeIf { it.isNotBlank() },
                    )

                    // 🔍 DEBUG: Payment success details
                    Timber.i("═══════════════════════════════════════════════════════════")
                    Timber.i("✅ ORDER PAYMENT RECORDED SUCCESSFULLY")
                    Timber.i("   paymentId: ${receipt.paymentId}")
                    Timber.i("   orderId: $orderId")
                    Timber.i("   ─────────────────────────────────────────────────────")
                    Timber.i("   💰 RECORDED AMOUNTS:")
                    Timber.i("      amount: ${receipt.amount}")
                    Timber.i("      tipAmount: ${receipt.tipAmount}")
                    Timber.i("   ─────────────────────────────────────────────────────")
                    Timber.i("   🧾 RECEIPT:")
                    Timber.i("      receiptUrl: ${receipt.receiptUrl}")
                    Timber.i("      accessKey: ${receipt.accessKey}")
                    Timber.i("═══════════════════════════════════════════════════════════")
                    Timber.i("📝 NOTE: Backend should have deducted inventory if order is now PAID")

                    Result.success(receipt)
                }

                response.code() == 401 -> {
                    Timber.w("⚠️ Unauthorized (401) - Token may be expired")
                    Result.failure(
                        BackendHttpException(
                            statusCode = response.code(),
                            message = "Token de autenticación inválido o expirado. " +
                                    "Por favor, cierra sesión y vuelve a iniciar sesión."
                        )
                    )
                }

                response.code() == 403 -> {
                    Timber.w("⚠️ Forbidden (403) - Missing payments:create permission")
                    Result.failure(
                        BackendHttpException(
                            statusCode = response.code(),
                            message = "No tienes permisos para registrar pagos. " +
                                    "Contacta al administrador de la sucursal."
                        )
                    )
                }

                response.code() == 404 -> {
                    // 🔴 El 404 tiene que decir POR QUÉ (auditoría 2 de Codex, 2026-09-07). Este
                    // mismo mensaje lo produce «la orden ya no existe» Y «venue equivocado / ruta
                    // caída», y el worker reproducía el segundo como VENTA RÁPIDA sobre una orden
                    // viva: otra terminal la volvía a cobrar. El `code` del servidor viaja tal cual
                    // en el error; si el cuerpo no lo trae, queda null y nadie puede suponerlo.
                    val errorCode = parseBackendErrorCode(response.errorBody()?.string())
                    Timber.w("⚠️ Not Found (404) - Venue or Order not found | code=$errorCode")
                    Result.failure(
                        BackendHttpException(
                            statusCode = response.code(),
                            message = "Cuenta no encontrada. Verifica que la cuenta existe.",
                            errorCode = errorCode
                        )
                    )
                }

                response.code() == 409 -> {
                    // 409 Conflict: Orden ya está completamente pagada.
                    // 🔴 Este es el caso real que SyncOutcome.classifySyncFailure() debe
                    // reconocer como Synced — antes viajaba como Exception genérica y el
                    // worker tenía que adivinarlo leyendo texto. Ver BackendHttpException.kt.
                    Timber.w("⚠️ Conflict (409) - Order already fully paid")
                    Result.failure(
                        BackendHttpException(
                            statusCode = response.code(),
                            message = "Esta cuenta ya está completamente pagada."
                        )
                    )
                }

                response.code() == 429 -> {
                    Timber.w("⚠️ Rate Limit (429) - Too many requests")
                    Result.failure(
                        BackendHttpException(
                            statusCode = response.code(),
                            message = "Demasiadas solicitudes. Por favor, espera un momento e intenta nuevamente."
                        )
                    )
                }

                response.code() in 500..599 -> {
                    Timber.e("❌ Server Error (${response.code()}) - ${response.message()}")
                    Result.failure(
                        BackendHttpException(
                            statusCode = response.code(),
                            message = "Error del servidor (${response.code()}). " +
                                    "Por favor, intenta nuevamente en unos minutos."
                        )
                    )
                }

                else -> {
                    val errorMessage = parseBackendErrorMessage(
                        rawBody = response.errorBody()?.string(),
                        fallback = response.message()
                    )
                    Timber.e("❌ Unknown error (${response.code()}) - $errorMessage")
                    Result.failure(
                        BackendHttpException(
                            statusCode = response.code(),
                            message = "Error desconocido (${response.code()}): $errorMessage"
                        )
                    )
                }
            }
        } catch (e: IOException) {
            // NO envolver: classifySyncFailure() (SyncOutcome.kt) necesita la IOException
            // intacta para clasificarla como Retryable. Ver BackendHttpException.kt.
            Timber.w(e, "⚠️ Network error recording order payment (will be retried)")
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to record order payment")
            Result.failure(
                Exception(
                    "Error registrando el pago: ${e.message ?: "Error desconocido"}. " +
                            "Verifica tu conexión a internet."
                )
            )
        }
    }

    /**
     * Construye el OrderPaymentRequest DTO a partir de domain models.
     *
     * **Diferencias vs FastPaymentRequest:**
     * - Incluye venueId en body (además del path)
     * - Incluye paidProductsId (para split payments)
     *
     * **TODO:** Cuando se implemente split payments, obtener paidProductsId
     * de la orden actual. Por ahora se envía lista vacía (full payment).
     */
    private fun buildOrderPaymentRequest(
        context: PaymentContext.OrderPayment,
        cardDetails: CardDetails,
        authorizationNumber: String,
        referenceNumber: String,
    ): OrderPaymentRequest {
        // ✅ CASH vs CARD: Determine payment method
        val isCashPayment = context.merchantAccountId == null

        return OrderPaymentRequest(
            // Venue ID (requerido en body además del path)
            venueId = context.venueId,

            // Amounts: Backend expects centavos (10000 = $100.00)
            amount = (context.amount * 100.toBigDecimal()).toInt(),
            tip = (context.tip * 100.toBigDecimal()).toInt(),

            // Payment metadata
            status = "COMPLETED",
            method = cardDetails.toPaymentMethod(),
            source = "AVOQADO_TPV",
            splitType = context.splitType.value,
            staffId = context.staffId,
            shiftIdDeLaVenta = context.shiftId.takeIf { context.isOfflineReplay },
            isOfflineReplay = context.isOfflineReplay.takeIf { it },
            // Sólo efectivo: en una fila de tarjeta `createdAt` es la hora del encolado tras fallar el registro, no la del cobro.
            createdAtLocal = context.createdAtLocal.takeIf { context.isOfflineReplay && cardDetails.isCash },
            edadDelIntentoMs = edadDelCobro(context.capturadoEnAparato, context.createdAtLocal.takeIf { context.isOfflineReplay }, cardDetails),

            // ⭐ SPLIT PAYMENT: Product IDs for PERPRODUCT mode
            paidProductsId = context.paidProductIds,

            // Card details from Blumon SDK
            authorizationNumber = authorizationNumber,
            referenceNumber = referenceNumber,
            maskedPan = cardDetails.maskedPan,
            cardBrand = if (cardDetails.cardBrand == CardBrand.UNKNOWN) null else cardDetails.cardBrand.backendName, // Use backendName for Prisma enum compatibility
            entryMode = cardDetails.entryMode.toBackendString(),

            // Currency and international
            currency = "MXN",
            isInternational = cardDetails.isInternational,
            issuerCountryCode = cardDetails.issuerCountryCode,
            issuerCountrySource = cardDetails.issuerCountrySource?.apiValue,

            // Optional rating: Send numeric rating as string (1-5 stars)
            reviewRating = context.rating?.toString(),

            // ⭐ RECONCILIATION: null = cash (no processor cost), CUID = card payment
            merchantAccountId = context.merchantAccountId,

            // 💸 Blumon Operation Number (2025-12-16) - For refunds without webhook
            // This comes from response.operation in SaleIccResponse
            blumonOperationNumber = context.blumonOperationNumber,

            // ⭐ Device Serial Number for Terminal attribution (2026-01-08)
            // Links payment to the Terminal that processed it (for device-based reporting)
            deviceSerialNumber = context.deviceSerialNumber,

            // 📸 NON-BLOCKING PROOF-OF-SALE (2026-03-10)
            isPortabilidad = context.isPortabilidad.takeIf { it },
            serialNumbers = context.serialNumbers.takeIf { it.isNotEmpty() },

            // 🛡️ IDEMPOTENCY KEY (2026-04-08) - Stripe/Square/Toast pattern
            // Generated ONCE per logical payment attempt in PaymentViewModel.startPayment()
            // and persisted through all retries of that attempt.
            idempotencyKey = context.idempotencyKey,

            // 📡 POS→TPV arbitration link — closes the TerminalPaymentRequest row server-side
            terminalPaymentRequestId = context.terminalPaymentRequestId,
        )
    }

    /**
     * Build OrderPaymentRequest from AngelPayPayment context.
     * AngelPay uses the same backend endpoint as Blumon for order payments.
     */
    private fun buildAngelPayOrderPaymentRequest(
        context: PaymentContext.AngelPayPayment,
        cardDetails: CardDetails,
        authorizationNumber: String,
        referenceNumber: String,
    ): OrderPaymentRequest {
        return OrderPaymentRequest(
            venueId = context.venueId,
            amount = (context.amount * 100.toBigDecimal()).toInt(),
            tip = (context.tip * 100.toBigDecimal()).toInt(),
            status = "COMPLETED",
            method = cardDetails.toPaymentMethod(),
            source = "AVOQADO_TPV",
            splitType = "FULLPAYMENT",
            staffId = context.staffId,
            shiftIdDeLaVenta = context.shiftId.takeIf { context.isOfflineReplay },
            isOfflineReplay = context.isOfflineReplay.takeIf { it },
            // Sólo efectivo: en una fila de tarjeta `createdAt` es la hora del encolado tras fallar el registro, no la del cobro.
            createdAtLocal = context.createdAtLocal.takeIf { context.isOfflineReplay && cardDetails.isCash },
            edadDelIntentoMs = edadDelCobro(context.capturadoEnAparato, context.createdAtLocal.takeIf { context.isOfflineReplay }, cardDetails),
            authorizationNumber = authorizationNumber,
            referenceNumber = referenceNumber,
            maskedPan = cardDetails.maskedPan,
            cardBrand = if (cardDetails.cardBrand == CardBrand.UNKNOWN) null else cardDetails.cardBrand.backendName,
            entryMode = cardDetails.entryMode.toBackendString(),
            currency = "MXN",
            isInternational = cardDetails.isInternational,
            issuerCountryCode = cardDetails.issuerCountryCode,
            issuerCountrySource = cardDetails.issuerCountrySource?.apiValue,
            reviewRating = context.rating?.toString(),
            merchantAccountId = context.merchantAccountId,
            deviceSerialNumber = context.deviceSerialNumber,
            // 📸 NON-BLOCKING PROOF-OF-SALE (serialized inventory / SIM) — empty for normal payments
            isPortabilidad = context.isPortabilidad.takeIf { it },
            serialNumbers = context.serialNumbers.takeIf { it.isNotEmpty() },
            idempotencyKey = context.idempotencyKey, // 🛡️ Idempotency key (2026-04-08)
            terminalPaymentRequestId = context.terminalPaymentRequestId, // 📡 POS→TPV arbitration link
        )
    }

    /**
     * hz:nube0000:na45839e: una TARJETA que se registra tarde dice hace cuántos ms fue, para la hora de la cocina. Desde que se abrió
     * el intento (`capturadoEnAparato`, la libreta) o, si no viene, desde que se guardó en la cola (`QueuedPayment.createdAt`). Las dos
     * están en Room: sobreviven a reiniciar. Es una duración: un reloj corrido no la cambia; si lo atrasan, 0.
     */
    private fun edadDelCobro(capturadoEnAparato: Long?, guardadoEnColaMs: Long?, cardDetails: CardDetails): Long? =
        (capturadoEnAparato ?: guardadoEnColaMs)?.takeIf { !cardDetails.isCash }?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) }

    private fun OrderPaymentRequest.normalizedCashMerchantAccount(): OrderPaymentRequest {
        if (method != "CASH" || merchantAccountId.isNullOrBlank()) {
            return this
        }

        Timber.w(
            "⚠️ [OrderPaymentRecorder] Dropping merchantAccountId for CASH payment before backend recording | " +
                    "merchant=${merchantAccountId.take(8)}..."
        )
        return copy(merchantAccountId = null)
    }
}
