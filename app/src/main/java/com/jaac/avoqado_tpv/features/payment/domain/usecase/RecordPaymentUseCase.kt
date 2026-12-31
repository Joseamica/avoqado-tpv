package com.jaac.avoqado_tpv.features.payment.domain.usecase

import androidx.annotation.VisibleForTesting
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.interceptors.RespuestaAjenaException
import com.jaac.avoqado_tpv.features.payment.domain.model.withShiftBelonging
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.data.repository.OrderPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import com.jaac.avoqado_tpv.features.payment.domain.sync.classifySyncFailure
import com.jaac.avoqado_tpv.features.payment.domain.model.withQueueClaimToken
import com.jaac.avoqado_tpv.features.verification.data.ActionableSalesRepository
import kotlinx.coroutines.delay
import timber.log.Timber
import javax.inject.Inject

/** Marcador sin reemplazar la excepción original: el contrato previo conserva su identidad y diagnóstico. */
class CashAdmissionRejectedException(error: Throwable) : IllegalStateException(error.message ?: "No se pudo admitir el efectivo en Caja.") {
    companion object {
        fun identifica(error: Throwable?): Boolean = error is CashAdmissionRejectedException ||
            error?.suppressed?.any { it is CashAdmissionRejectedException } == true
        fun marcar(error: Throwable): Throwable {
            if (!identifica(error)) error.addSuppressed(CashAdmissionRejectedException(error))
            return error
        }
    }
}

/**
 * El efectivo NO tocó la red: la franja ya dice que el servidor no contesta. Es un `ConnectException`
 * («no se conectó»), así que la cola lo trata como cualquier falla de red: Retryable, con su misma llave. Como nada salió por
 * el cable, nada se pudo duplicar (encargo 97042c; misma idea que `RendirseRapido` de ANDROID).
 */
class ServidorSinContestarException : java.net.ConnectException("Sin conexión con el servidor: la venta se guardó en la terminal y se manda sola")

/** No es un rechazo de admisión: el dinero existente conserva su dueño y necesita consulta. */
class CashOwnerReviewRequiredException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Use case que orquesta la grabación de pagos en el backend.
 *
 * **Strategy Pattern:**
 * Este use case selecciona automáticamente el PaymentRecorder correcto
 * basándose en el tipo de PaymentContext (sealed class).
 *
 * **Responsabilidades:**
 * 1. Decidir qué recorder usar (Fast vs Order)
 * 2. Delegar la grabación al recorder apropiado
 * 3. (Futuro) Manejar retry logic
 * 4. (Futuro) Implementar offline queue
 *
 * **Por qué esta abstracción:**
 * - PaymentViewModel NO sabe si está procesando fast payment u order payment
 * - El ViewModel solo llama: `recordPaymentUseCase(context, ...)`
 * - Este UseCase encapsula la lógica de selección
 * - Exhaustive when garantiza que manejemos todos los casos
 *
 * **Flujo:**
 * ```
 * PaymentViewModel
 *   ↓ calls
 * RecordPaymentUseCase
 *   ↓ selects
 * FastPaymentRecorder OR OrderPaymentRecorder
 *   ↓ calls
 * Backend API (Retrofit)
 * ```
 *
 * **Ventajas:**
 * 1. ✅ Single Responsibility: Solo decide qué recorder usar
 * 2. ✅ Testeable: Mock recorders en unit tests
 * 3. ✅ Extensible: Fácil agregar RefundRecorder, SplitPaymentRecorder, etc.
 * 4. ✅ Type-safe: Sealed class garantiza exhaustive when
 *
 * **Ejemplo de uso:**
 * ```kotlin
 * // Fast payment
 * val fastContext = PaymentContext.FastPayment(...)
 * val result = recordPaymentUseCase(fastContext, cardDetails, auth, ref)
 * // → Automáticamente usa FastPaymentRecorder
 *
 * // Order payment (futuro)
 * val orderContext = PaymentContext.OrderPayment(orderId = "order_123", ...)
 * val result = recordPaymentUseCase(orderContext, cardDetails, auth, ref)
 * // → Automáticamente usa OrderPaymentRecorder
 * ```
 */
class RecordPaymentUseCase @Inject constructor(
    private val fastPaymentRecorder: FastPaymentRecorder,
    private val orderPaymentRecorder: OrderPaymentRecorder,
    private val paymentQueueRepository: PaymentQueueRepository,
    private val shiftRepository: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository,
    /** «Pendientes» sin señal: la venta con SIM recién registrada se guarda en la terminal. null en pruebas viejas. */
    private val actionableSales: ActionableSalesRepository? = null,
    /**
     * La franja de conexión (latido HTTP, 2 fallos seguidos). null en pruebas viejas = como antes. Sólo la lee el efectivo en
     * vivo: si ya se sabe que el servidor no contesta ([ConnectionStateManager.servidorMudo]), no se le pregunta (97042c).
     */
    private val conexion: com.jaac.avoqado_tpv.core.util.ConnectionStateManager? = null,
    /** hz:80ad6cb1:D2 (Codex c-plan-b #2): cuenta el alta del efectivo como escritura en curso hasta que su transacción termina. */
    private val reloj: com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola? = null,
    /** hz:14c40593:D5: el efectivo de una mesa sube con la versión de la cuenta que se vio al cobrarla. */
    private val libreta: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger? = null,
) {
    private suspend fun revisionDeDueno(context: PaymentContext, reference: String, cause: Throwable? = null): CashOwnerReviewRequiredException {
        val compatible = runCatching { shiftRepository.contratoDelPagoGuardadoCoincide(context, reference) }.getOrDefault(false)
        // 🔴 a1ff27: si esa fila ya no se sube sola, decirlo; «ya está guardada» a secas hace creer que no falta nada.
        val revisar = compatible && runCatching { shiftRepository.pagoGuardadoNecesitaRevision(context.venueId, reference) }.getOrDefault(false)
        return CashOwnerReviewRequiredException(when {
            revisar -> "La venta ya está guardada en la terminal, pero no se pudo subir: necesita revisión. Pide apoyo al gerente; no vuelvas a cobrarla."
            compatible -> "La venta ya está guardada; no vuelvas a cobrarla."
            else -> "El registro previo no coincide con la referencia, el importe o el pedido. Revísalo antes de volver a cobrar."
        }, cause)
    }

    companion object {
        /**
         * Número máximo de intentos para grabar un pago antes de marcarlo como fallido.
         *
         * **Backoff exponencial:**
         * - Intento 1: Inmediato
         * - Intento 2: +500ms delay
         * - Intento 3: +1s delay
         * - Intento 4: +2s delay
         * - Intento 5: +4s delay
         *
         * Total: ~7.5s de intentos antes de ir a la cola offline
         */
        internal const val MAX_RETRIES = 5

        /**
         * Delay inicial en milisegundos para el primer retry.
         * Se duplica exponencialmente en cada intento: 500ms → 1s → 2s → 4s
         */
        internal const val INITIAL_RETRY_DELAY_MS = 500L

        /** ¿Vale la pena repetirlo en vivo? La regla de [isRetryable]; la comparte el registro del motor (`LedgerApprovalRecovery`). */
        internal fun seRepiteEnVivo(error: Throwable?): Boolean =
            classifySyncFailure(error) is SyncOutcome.Retryable && error !is RespuestaAjenaException
    }
    /**
     * Graba el pago en el backend usando el recorder apropiado.
     *
     * **Proceso:**
     * 1. Analiza el tipo de PaymentContext (sealed class)
     * 2. Selecciona el recorder correcto:
     *    - FastPayment → FastPaymentRecorder
     *    - OrderPayment → OrderPaymentRecorder
     * 3. Delega la grabación al recorder
     * 4. Retorna Result<PaymentReceipt>
     *
     * **Nota sobre error handling:**
     * Los errores de red (timeout, 500, etc.) son manejados por los recorders.
     * Este UseCase solo se encarga de la selección del recorder correcto.
     *
     * En el futuro, este UseCase puede agregar:
     * - Retry logic (3 intentos con exponential backoff)
     * - Offline queue (guardar en Room DB si no hay red)
     * - Idempotency checks (evitar duplicados usando referenceNumber)
     *
     * @param context Contexto del pago (FastPayment o OrderPayment)
     * @param cardDetails Detalles de la tarjeta extraídos del Blumon SDK
     * @param authorizationNumber Código de autorización de Blumon
     * @param referenceNumber Número de referencia de Blumon (único por transacción)
     * @return Result con PaymentReceipt o Exception
     *
     * **Ejemplo:**
     * ```kotlin
     * val context = PaymentContext.FastPayment(
     *     venueId = "venue_123",
     *     staffId = "staff_456",
     *     amount = BigDecimal("50.00"),
     *     tip = BigDecimal("5.00")
     * )
     *
     * val cardDetails = CardDetails(
     *     maskedPan = "411111******1111",
     *     cardBrand = CardBrand.VISA,
     *     entryMode = CardEntryMode.CHIP,
     *     isInternational = false
     * )
     *
     * val result = recordPaymentUseCase(
     *     context = context,
     *     cardDetails = cardDetails,
     *     authorizationNumber = "502511",
     *     referenceNumber = "000000188231"
     * )
     *
     * result.onSuccess { receipt ->
     *     println("✅ Payment recorded: ${receipt.receiptUrl}")
     * }.onFailure { error ->
     *     println("❌ Error: ${error.message}")
     * }
     * ```
     */
    suspend operator fun invoke(
        context: PaymentContext,
        cardDetails: CardDetails,
        authorizationNumber: String,
        referenceNumber: String,
        alreadyQueued: Boolean = false,
        /** Efectivo de un folio de «Pedidos por pagar»: repite aunque nadie conteste; en la cola pierde su comanda de apoyo (hz:nube0000:na541080). */
        insistir: Boolean = false,
    ): Result<PaymentReceipt> {
        // Seleccionar recorder basado en contexto (exhaustive when)
        val recorder = when (context) {
            is PaymentContext.FastPayment -> {
                Timber.d("📍 Using FastPaymentRecorder for fast payment")
                fastPaymentRecorder
            }

            is PaymentContext.OrderPayment -> {
                Timber.d("📍 Using OrderPaymentRecorder for order payment (orderId=${context.orderId})")
                orderPaymentRecorder
            }

            is PaymentContext.AngelPayPayment -> {
                // 🔶 ANGELPAY: Route based on whether it's a fast or order payment
                if (context.orderId != null) {
                    Timber.d("📍 Using OrderPaymentRecorder for AngelPay order payment (orderId=${context.orderId})")
                    orderPaymentRecorder
                } else {
                    Timber.d("📍 Using FastPaymentRecorder for AngelPay fast payment")
                    fastPaymentRecorder
                }
            }

            is PaymentContext.RefundPayment -> {
                // 🔐 REFUNDS: Use dedicated RecordRefundUseCase instead
                // Refunds follow a different flow:
                // 1. SDK processes TransType.REFUND
                // 2. RecordRefundUseCase records to backend
                // This UseCase is for SALES only
                Timber.e("❌ RefundPayment should use RecordRefundUseCase, not RecordPaymentUseCase")
                return Result.failure(
                    IllegalStateException(
                        "Refunds must be recorded via RecordRefundUseCase. " +
                        "Use PaymentViewModel's processRefund() method instead."
                    )
                )
            }
        }

        // El efectivo confirmado debe sobrevivir a la muerte del proceso durante el
        // PRIMER POST. El INSERT incluye su claim: el worker no compite con esta llamada.
        // El replay ya posee un claim y no vuelve a insertar ni a reclamar la misma fila.
        var recordingContext = if (cardDetails.isCash) context else shiftRepository.restaurarContextoDelIntento(context)
        val cashClaim = if (cardDetails.isCash && !alreadyQueued) {
            val owned = try { shiftRepository.pagoTieneDueno(context.venueId, context.idempotencyKey, referenceNumber) }
                catch (error: Exception) { return Result.failure(CashOwnerReviewRequiredException("No se pudo consultar el registro local de esta venta.", error)) }
            if (owned) return Result.failure(revisionDeDueno(context, referenceNumber))
            // hz:80ad6cb1:D2 (Codex c-plan-b #2): la fila se ve hasta que la transacción termina; Mesas espera hasta entonces.
            val cuentaDelCobro = (context as? PaymentContext.OrderPayment)?.orderId ?: (context as? PaymentContext.AngelPayPayment)?.orderId
            // hz:14c40593:D5: lo que manda la tablet no lo leyó esta terminal.
            val llave = context.idempotencyKey
            if (cuentaDelCobro != null && llave != null && context.terminalPaymentRequestId == null) libreta?.efectivoDeLaCuentaVista(llave, cuentaDelCobro)
            val guardando: suspend (suspend () -> QueuedPayment) -> QueuedPayment = { alta ->
                reloj?.escribiendo(setOfNotNull(cuentaDelCobro?.takeIf(String::isNotBlank)), alta) ?: alta()
            }
            try {
                guardando { shiftRepository.guardarNuevaObligacionDeCaja(context.venueId, terminalRequestId = context.terminalPaymentRequestId) { belonging ->
                    recordingContext = context.withShiftBelonging(belonging)
                    val payment = QueuedPayment.desdeContexto(
                        context = recordingContext,
                        orderNumber = (context as? PaymentContext.AngelPayPayment)?.orderNumber,
                        cardDetails = cardDetails,
                        authorizationNumber = authorizationNumber,
                        referenceNumber = referenceNumber,
                        error = null,
                    )
                    paymentQueueRepository.enqueueAndClaim(payment).getOrThrow()
                } }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (error: Exception) {
                val existing = runCatching { shiftRepository.pagoTieneDueno(context.venueId, context.idempotencyKey, referenceNumber) }.getOrElse { true }
                return Result.failure(if (existing) revisionDeDueno(context, referenceNumber, error)
                    else CashAdmissionRejectedException.marcar(error))
              }
        } else null
        if (cashClaim != null && (cashClaim.queueId <= 0 || cashClaim.claimToken.isNullOrBlank())) {
            return Result.failure(IllegalStateException("El efectivo no tiene un registro local reservado"))
        }

        // Un throw/cancel conserva SYNCING: tras vencer el claim el worker retoma esta
        // misma identidad. Nunca se borra o reinserta dinero para manejar una cancelación.
        // 📴 Efectivo en vivo con la franja de «sin servidor» (hay internet, el servidor no contesta): la fila ya está guardada
        // y reclamada; no se le pregunta y se suelta a la cola al instante. Tarjeta y replay del worker (alreadyQueued) no cambian.
        val result = if (cashClaim != null && conexion?.servidorMudo() == true) {
            Timber.w("📴 Efectivo con el servidor sin contestar: queda en la cola sin intentar | ref=$referenceNumber")
            Result.failure(ServidorSinContestarException())
        } else recordPaymentWithRetry(
            recorder = recorder,
            context = recordingContext.withQueueClaimToken(cashClaim?.claimToken ?: recordingContext.queueClaimToken),
            cardDetails = cardDetails,
            authorizationNumber = authorizationNumber,
            referenceNumber = referenceNumber,
            unSoloPlazo = cashClaim != null && !insistir,
        )
        if (cashClaim != null) {
            val token = requireNotNull(cashClaim.claimToken)
            if (result.isSuccess) {
                paymentQueueRepository.markSynced(cashClaim.queueId, token)
            } else {
                paymentQueueRepository.release(
                    cashClaim.queueId, token, cashClaim.retryCount,
                    result.exceptionOrNull()?.message ?: "No se pudo confirmar el registro de efectivo",
                )
            }
        }
        result.getOrNull()?.let { actionableSales?.recordarVentaConSim(recordingContext, it) }
        return result
    }

    /**
     * Intenta grabar el pago con retry automático en caso de errores transitorios.
     *
     * **Estrategia de retry:**
     * - Máximo 5 intentos
     * - Exponential backoff: 500ms → 1s → 2s → 4s
     * - La clasificación retry-vs-stop delega en [classifySyncFailure] (ver [isRetryable]),
     *   por CÓDIGO HTTP — nunca por texto del mensaje.
     *
     * **Se reintenta (SyncOutcome.Retryable):**
     * - 401/403/405 — casi siempre es la SESIÓN, no el pago (ver KDoc de [classifySyncFailure])
     * - 409 — NO afirma que el pago se registró; el reintento idempotente real da 200
     * - 408/429 — "reintenta", no "no"
     * - 5xx, IOException (red/timeout), y cualquier error desconocido
     *
     * **NO se reintenta:**
     * - 400/404/422 (SyncOutcome.Permanent) — error de negocio real, reintentar no cambia el resultado
     *
     * **Ejemplo de log:**
     * ```
     * 📡 Recording payment (attempt 1/5)
     * ⚠️ Retriable error (attempt 1/5): Error del servidor (502)
     * 🔄 Retry attempt 2/5 in 500ms...
     * 📡 Recording payment (attempt 2/5)
     * ✅ Payment recorded successfully after 2 attempts
     * ```
     */
    private suspend fun recordPaymentWithRetry(
        recorder: PaymentRecorder,
        context: PaymentContext,
        cardDetails: CardDetails,
        authorizationNumber: String,
        referenceNumber: String,
        /** Efectivo en vivo: si se agotó un plazo sin respuesta, no se espera otro (ver abajo). */
        unSoloPlazo: Boolean = false,
    ): Result<PaymentReceipt> {
        var lastError: Exception? = null
        // Encargo 29ef3d (Codex r1): el último error puede ser un plazo vencido aunque un intento anterior SÍ tuviera
        // respuesta (500, 429…). Ése viaja como `suppressed` del final para que la cola cuente la pasada.
        var ultimoConRespuesta: Throwable? = null

        for (attemptIndex in 0 until MAX_RETRIES) {
            val attemptNumber = attemptIndex + 1

            // Delay exponencial ANTES del intento (excepto el primero)
            if (attemptIndex > 0) {
                val delayMs = INITIAL_RETRY_DELAY_MS * (1 shl (attemptIndex - 1)) // 2^(n-1)
                Timber.w("🔄 Retry attempt $attemptNumber/$MAX_RETRIES in ${delayMs}ms...")
                delay(delayMs)
            }

            Timber.d("📡 Recording payment (attempt $attemptNumber/$MAX_RETRIES)")

            // Intentar grabar el pago
            val result = recorder.recordPayment(
                context = context,
                cardDetails = cardDetails,
                authorizationNumber = authorizationNumber,
                referenceNumber = referenceNumber,
            )

            // ✅ Si fue exitoso, retornar inmediatamente
            if (result.isSuccess) {
                if (attemptIndex > 0) {
                    Timber.i("✅ Payment recorded successfully after $attemptNumber attempts")
                }
                return result
            }

            // ❌ Analizar el error
            val exception = result.exceptionOrNull()
            // Otro intento con la misma versión sólo puede ocultar el 426 con un error de red.
            if (exception is BackendHttpException && exception.statusCode == 426) return result
            lastError = exception as? Exception
            if (exception != null && !com.jaac.avoqado_tpv.features.payment.domain.sync.nadieContesto(exception)) {
                ultimoConRespuesta = exception
            }

            if (exception is com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException) {
                ultimoConRespuesta?.takeIf { it !== exception }?.let { runCatching { exception.addSuppressed(it) } } // igual que al final
                return result
            }

            // Determinar si es un error retriable
            val isRetriable = isRetryable(exception)

            if (!isRetriable) {
                Timber.w("⚠️ Non-retriable error, stopping retries: ${exception?.message}")
                return result
            }

            Timber.w("⚠️ Retriable error (attempt $attemptNumber/$MAX_RETRIES): ${exception?.message}")

            // hz:cceb81fb:D1 (founder, 31-dic): el efectivo ya está guardado y la cola lo sube con la misma llave. Si el servidor se cuelga
            // antes de que salga la franja, la cajera espera UN plazo (~10 s), no cinco (~60 s medidos). Lo que falla al instante (sin
            // internet, 503) sí se repite: no la hace esperar. Lo quitado el 21-nov (97042c) contaba también esas fallas.
            if (unSoloPlazo && exception is java.io.InterruptedIOException) {
                Timber.w("📴 Efectivo: el servidor no contestó en su plazo; queda en la cola | ref=$referenceNumber")
                break
            }
        }

        // Si llegamos aquí, no hubo registro en vivo
        Timber.e("❌ Payment recording failed")
        val errorFinal = lastError
        val conRespuesta = ultimoConRespuesta
        if (errorFinal != null && conRespuesta != null && conRespuesta !== errorFinal) {
            runCatching { errorFinal.addSuppressed(conRespuesta) }
        }
        return Result.failure(
            lastError ?: Exception("Error registrando el pago después de $MAX_RETRIES intentos")
        )
    }

    /**
     * ¿Vale la pena reintentar este error?
     *
     * Antes esto encadenaba ~18 `message.contains(...)`, incluido `Regex("5\\d{2}")` que
     * hacía match contra CUALQUIER "5XX" dentro del texto — un monto de $500.00 o una
     * referencia que contuviera "500" marcaban el error como reintentable por accidente.
     * Un cambio de wording del backend (traducción, mensaje reescrito) podía además
     * romper la clasificación en silencio: un error transitorio se volvía permanente o
     * al revés. Ver spec §4.2 F-5.
     *
     * Ahora delega en el clasificador único por código HTTP ([classifySyncFailure], Task 1).
     *
     * **Cambios de comportamiento deliberados vs. la versión anterior** (no es un bug,
     * es intencional — ver KDoc de [classifySyncFailure] / [SyncOutcome]):
     * - 401/403 antes paraban el retry aquí. Ahora reintentan — casi siempre son la
     *   SESIÓN, no el pago (un refresh de token atorado tras Doze puede devolver el 401
     *   original con el token aún válido; marcarlo permanente mataba pagos ya cobrados
     *   para siempre).
     * - 429 antes paraba el retry aquí. Ahora reintenta — un 429 significa "espera y
     *   reintenta", no "nunca", y esta función YA implementa backoff exponencial.
     * - 409 (el backend ya tiene el pago) ahora también para el retry — pero a
     *   diferencia de 400/404/422, no es un error de negocio: es la señal de que
     *   reintentar ya no tiene caso.
     * - [RespuestaAjenaException] (rechazó algo que no es Avoqado) tampoco se insiste aquí, pero SÍ en la cola: insistir
     *   retrasaba el aviso de «cobrado» al POS (Codex r1, hz:5cb412ad:D1).
     *
     * @param error El error a analizar (debe llegar intacto — ver BackendHttpException.kt)
     * @return true si vale la pena reintentar
     */
    @VisibleForTesting
    internal fun isRetryable(error: Throwable?): Boolean = seRepiteEnVivo(error)
}

/**
 * Una venta con SIM recién registrada (en vivo, al subirla desde la cola o por el registro del motor) queda en «Pendientes» de la terminal: si
 * se reinicia sin señal antes de la primera foto, la venta sigue ahí. Todos los cobros (PAX y Nexgo) pasan por aquí.
 * Nunca cambia el resultado del cobro.
 */
internal suspend fun ActionableSalesRepository.recordarVentaConSim(context: PaymentContext, receipt: PaymentReceipt) {
    val (portabilidad, seriales, orden) = when (context) {
        is PaymentContext.FastPayment -> Triple(context.isPortabilidad, context.serialNumbers, context.orderReference)
        is PaymentContext.OrderPayment -> Triple(context.isPortabilidad, context.serialNumbers, null)
        is PaymentContext.AngelPayPayment -> Triple(context.isPortabilidad, context.serialNumbers, context.orderNumber)
        is PaymentContext.RefundPayment -> return
    }
    if (seriales.isEmpty() || receipt.paymentId.isBlank()) return
    try {
        addLocalSale(receipt.paymentId, context.amount, orden, portabilidad, seriales, context.venueId, context.staffId)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "📋 No se pudo guardar la venta con SIM en Pendientes | paymentId=${receipt.paymentId}")
    }
}
