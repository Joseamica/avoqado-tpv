package com.jaac.avoqado_tpv.features.payment.domain.repository

import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment

/**
 * Repository interface for offline payment queue.
 *
 * **Purpose:** Abstract Room database operations for payment queueing.
 *
 * **Responsibilities:**
 * - Enqueue failed payment recordings
 * - Retrieve pending payments for retry
 * - Update sync status after retry attempts
 * - Provide queue statistics for UI
 *
 * **Implementation:** PaymentQueueRepositoryImpl (maps between domain models and Room entities)
 *
 * **Injected Into:**
 * - PaymentViewModel: Enqueue payments when backend recording fails
 * - PaymentSyncWorker: Fetch and retry pending payments
 *
 * **World-Class Pattern:**
 * - Square Terminal: QueueManager interface with LocalQueueManager implementation
 * - Toast POS: OfflinePaymentRepository with Room persistence
 * - Stripe Terminal: TransactionQueue interface with SQLite backing
 */
interface PaymentQueueRepository {

    /**
     * Enqueue a failed payment for later sync.
     *
     * **Use Case:** PaymentViewModel calls this when backend recording fails
     *
     * **Example:**
     * ```kotlin
     * result.onFailure { error ->
     *     val queuedPayment = QueuedPayment(
     *         referenceNumber = "000000188231",
     *         venueId = "venue_123",
     *         staffId = "staff_456",
     *         amount = BigDecimal("50.00"),
     *         tip = BigDecimal("5.00"),
     *         cardDetails = cardDetails,
     *         authorizationNumber = "502511"
     *     )
     *     queueRepository.enqueue(queuedPayment)
     * }
     * ```
     *
     * **Idempotency:** Duplicate referenceNumber ignored (UNIQUE constraint in DB)
     *
     * **Cancellation (F-9, Fix round 3):** the persistence write survives cancellation of the
     * calling scope (e.g. `viewModelScope` cleared mid-flow when a screen closes). The card is
     * already charged by the time this is called — the write is this payment's entire safety
     * net, not abortable work. Same guarantee `PaymentAttemptLedger`'s post-SDK marks give
     * (`NonCancellable + Dispatchers.IO`), applied here for the same reason.
     *
     * @param payment Payment to queue
     * @return Result.success(Unit) if queued, Result.failure if error
     */
    suspend fun enqueue(payment: QueuedPayment): Result<Unit>

    /** Guarda el efectivo ya confirmado y su claim en UN INSERT antes del primer POST.
     * Un worker sólo puede recuperarlo cuando venza el claim; nunca compite con ese POST.
     * Una referencia duplicada no se vuelve a enviar desde la pantalla.
     */
    suspend fun enqueueAndClaim(payment: QueuedPayment): Result<QueuedPayment>

    /**
     * Get all pending payments ordered by creation time (FIFO).
     *
     * **Use Case:** PaymentSyncWorker fetches these for retry
     *
     * **Example:**
     * ```kotlin
     * val pending = queueRepository.getAllPending()
     * pending.forEach { payment ->
     *     val result = recordPaymentUseCase(payment.toContext(), ...)
     *     if (result.isSuccess) {
     *         queueRepository.markSynced(payment.queueId, payment.claimToken!!)
     *     }
     * }
     * ```
     *
     * **Note:** PaymentSyncWorker no longer calls this directly — it uses [claimBatch] instead
     * (F-8), which returns only rows this call atomically claimed. [getAllPending] remains for
     * any other read-only caller that doesn't need claim semantics.
     *
     * @return List of queued payments (empty if none pending)
     */
    suspend fun getAllPending(): List<QueuedPayment>

    /**
     * Mark payment as successfully synced to backend — compare-and-swap on [token] (F-8, Fix
     * round 1). Pass the `claimToken` the row was obtained with (from `claimBatch`). Returns
     * 0 when another worker has since reclaimed the row (stale-claim race) — the caller MUST
     * treat that as "not my row anymore", never as a failure to retry: the backend call that
     * got you here already succeeded.
     *
     * **Use Case:** PaymentSyncWorker calls this after successful retry
     *
     * **Post-Sync:** Payment status changed to SUCCESS (can be cleaned up after 7 days)
     *
     * @param queueId Unique queue ID (not referenceNumber)
     * @param token The claim_token this worker obtained the row under
     * @return Rows affected (0 = another worker reclaimed this row first)
     */
    suspend fun markSynced(queueId: Long, token: String): Int

    /**
     * Get count of pending-or-in-flight payments (for UI badge).
     *
     * **Includes SYNCING (Fix round 2):** a claimed-but-unresolved row is still money not yet
     * in the books — see [PendingPaymentDao.getPendingCount] for the incident this fixes.
     *
     * **Use Case:** Show "3 payments pending sync" badge in app
     *
     * **Example:**
     * ```kotlin
     * val count = queueRepository.getPendingCount()
     * if (count > 0) {
     *     showBadge("$count pagos pendientes")
     * }
     * ```
     *
     * @return Number of payments with status = PENDING or SYNCING
     */
    suspend fun getPendingCount(): Int

    /**
     * D4 (10-nov): la fila de la cola con esa referencia, o null si no está. El recibo «EN COLA» la vigila para decir
     * «ya quedó registrado» cuando la cola la sube; quien la lee decide si de verdad es SU venta (Codex r1). Por omisión
     * no emite nada (los dobles de prueba no tienen que implementarlo).
     */
    fun observarEstadoDeVenta(referenceNumber: String): kotlinx.coroutines.flow.Flow<EstadoEnCola?> =
        kotlinx.coroutines.flow.emptyFlow()

    /** hz:15ec4b14:D11: las tarjetas aprobadas que siguen sólo en esta terminal. Por omisión no emite nada (los dobles de prueba). */
    fun observarAprobadosPorSubir(): kotlinx.coroutines.flow.Flow<List<com.jaac.avoqado_tpv.core.data.local.dao.AprobadoPorSubir>> =
        kotlinx.coroutines.flow.emptyFlow()

    /**
     * hz:6e9bf65f:D12: el ticket que el SERVIDOR devolvió al subir la venta de esa [llave]. Quien sube lo recuerda ANTES de [markSynced], para
     * que el éxito que siga a la vista lo encuentre al ver su fila en SUCCESS. Sólo en memoria: si la app muere, ese éxito también.
     */
    fun recordarRecibo(llave: String?, recibo: PaymentReceipt) = Unit

    /** El ticket de [recordarRecibo], o null si esta terminal no lo recibió. */
    fun reciboDe(llave: String): PaymentReceipt? = null

    /**
     * Get count of failed payments (for UI warning).
     *
     * **Use Case:** Show alert "2 payments failed - contact support"
     *
     * @return Number of payments with status = FAILED
     */
    suspend fun getFailedCount(): Int

    /**
     * Delete old synced payments (cleanup after 7 days).
     *
     * **Use Case:** Prevent database bloat from old successful syncs
     *
     * **Called By:** Background cleanup worker (runs daily)
     *
     * @param daysAgo How many days ago to delete (default 7)
     */
    suspend fun deleteOldSyncedPayments(daysAgo: Int = 7)

    /**
     * Reset all TRANSIENT failed payments back to PENDING for retry — excludes rows marked
     * `permanent` (F-10): a genuine 400/404/422 business failure doesn't get fixed by
     * reconnecting, so resurrecting it would burn another 10 retry attempts on every
     * connectivity flap, forever, instead of settling into a stable FAILED state.
     *
     * **This is the AUTOMATIC path** — called on every reconnect
     * ([com.jaac.avoqado_tpv.core.presentation.viewmodels.HomeViewModel]). It must keep
     * excluding permanent rows; the escape hatch for those is
     * [resetAllFailedIncludingPermanent], gated behind a deliberate human tap.
     *
     * **Use Case:** When connection is restored, give transient failures another chance
     *
     * @return Number of payments reset
     */
    suspend fun resetAllFailed(): Int

    /**
     * Reset ALL failed payments — INCLUDING `permanent` ones — back to PENDING (F-10, fix
     * round 1). The deliberate HUMAN escape hatch: unlike [resetAllFailed] (the automatic
     * reconnect path, which must keep excluding permanent rows), this is only ever called
     * from an explicit operator action
     * ([com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceHealthViewModel.retryFailedPayments])
     * — e.g. after re-logging in past a stuck token refresh, or an admin fixing a venue
     * config. Also clears `permanent` back to `false`: if the underlying problem is still
     * there, the next sync attempt just re-marks it via [markPermanentlyFailed] — a
     * one-shot second chance, not blanket amnesty.
     *
     * @return Number of payments reset (transient + permanent)
     */
    suspend fun resetAllFailedIncludingPermanent(): Int

    /**
     * Marca un pago reclamado como fallo de negocio PERMANENTE — SOLO 400/404/422 (ver
     * `SyncOutcome.PERMANENT_HTTP_CODES`; 401/403 son Retryable desde fix round 1, casi
     * siempre son la sesión, no el pago) — compare-and-swap on [token] (F-8, F-10), igual
     * que [release]. A diferencia de [release], la fila NUNCA vuelve a PENDING
     * automáticamente: pasa directo a FAILED con `permanent = true`, para que
     * [resetAllFailed] no la resucite en cada reconexión (aunque
     * [resetAllFailedIncludingPermanent] sí puede, vía un tap humano deliberado).
     *
     * @param queueId Unique queue ID (not referenceNumber)
     * @param token El claim_token con el que este worker obtuvo la fila (de [claimBatch])
     * @param error Razón legible (de SyncOutcome.Permanent.reason)
     * @return Filas afectadas (0 = otro worker ya reclamó esta fila)
     */
    suspend fun markPermanentlyFailed(queueId: Long, token: String, error: String): Int

    /** Reclama hasta [limit] pagos para este worker. Ver spec §4.2 F-8. */
    suspend fun claimBatch(limit: Int): List<QueuedPayment>

    /**
     * Suelta un pago reclamado que falló de forma transitoria — compare-and-swap on [token]
     * (F-8, Fix round 1). [token] debe ser el `claimToken` con el que se obtuvo la fila (de
     * [claimBatch]). Devuelve 0 si otro worker ya reclamó esta fila (stale-claim race) — en
     * ese caso el llamador NUNCA debe reintentar el write, la fila ya no es suya.
     *
     * @param esperaMs cuánto falta para que pueda volver a subir (hz:ee73fffa:D1, su cita); 0 = ya
     * @return Filas afectadas (0 = otro worker ya reclamó esta fila)
     */
    suspend fun release(queueId: Long, token: String, retryCount: Int, error: String, esperaMs: Long = 0): Int

    /** hz:ee73fffa:D1 · ¿Hay una venta que ya puede subir (con la misma regla con que [claimBatch] la tomaría)? `false` si no se pudo leer. */
    suspend fun hayVentasPorSubir(): Boolean

    /** hz:ee73fffa:D1 · Ninguna venta pendiente espera su cita: volvió el SERVIDOR o una persona tocó «Reintentar». */
    suspend fun adelantarCitas(): Int
}

/**
 * D4: lo que el recibo necesita de la fila de una venta en la cola para decir, sin mentir, que ya quedó registrada.
 * [efectivo] usa el mismo criterio que «ventas guardadas» (`CASH-…` o autorización `EFECTIVO…`).
 */
data class EstadoEnCola(
    val estado: String,
    val llave: String?,
    val monto: String,
    val propina: String,
    val revision: Boolean,
    val efectivo: Boolean,
) {
    /**
     * D4 + Codex r1: ¿esta fila es ESE cobro en efectivo y subió sin nada pendiente?
     *  - `SUCCESS` y sin `requiere_revision`;
     *  - en efectivo: en tarjeta, `SUCCESS` también cubre un cobro que el servidor guardó con duda (segunda captura,
     *    pendiente), y eso no se debe dar por registrado;
     *  - la MISMA llave (no nula) y el mismo monto y propina: una fila vieja con la misma referencia no presta su registro.
     */
    fun esElEfectivoRegistrado(llaveDelCobro: String?, montoDelCobro: String?, propinaDelCobro: String?): Boolean {
        fun mismo(a: String?, b: String?) =
            a?.toBigDecimalOrNull()?.let { x -> b?.toBigDecimalOrNull()?.let { x.compareTo(it) == 0 } } == true
        return estado == "SUCCESS" && !revision && efectivo && llave != null && llave == llaveDelCobro &&
            mismo(monto, montoDelCobro) && mismo(propina, propinaDelCobro)
    }

    /** hz:nube0000:nac9e359: ESE cobro ya no sube solo; lo revisa una persona. */
    fun necesitaRevision(llaveDelCobro: String?): Boolean =
        llave != null && llave == llaveDelCobro && (estado == "FAILED" || revision)
}
