package com.jaac.avoqado_tpv.core.data.workers

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.CODIGO_ORDEN_INEXISTENTE
import com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import com.jaac.avoqado_tpv.features.payment.domain.sync.classifySyncFailure
import com.jaac.avoqado_tpv.features.payment.domain.sync.nadieContesto
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Payment Sync Worker
 *
 * Periodic background worker that retries failed payment recordings to the backend.
 * Follows Square Terminal and Toast POS patterns for offline payment queue.
 *
 * **Execution Pattern:**
 * - Runs every 15 minutes (configurable via Constraints), or immediately via
 *   PaymentSyncScheduler.runNow() right after a payment gets queued
 * - Claims a batch of pending payments from Room database (claimBatch — F-8)
 * - Attempts each payment EXACTLY ONCE per run — no loop, no delay() inside the
 *   worker (F-9). WHEN a sale may go again lives in ITS row (`proximo_intento_en`, hz:ee73fffa:D1): a run only
 *   claims the sales whose time has come, whoever asked for the run. The connection heartbeat asks for a run
 *   when one is due; the 15-min periodic run is the fallback.
 * - Updates queue status: SUCCESS, or back to PENDING/FAILED
 * - Continues to run even when app is closed (background worker)
 *
 * **Design Principles:**
 * - **Offline-first**: Payments succeed locally (Blumon SDK), then queue for backend sync
 * - **Idempotent**: Backend uses Blumon referenceNumber to prevent duplicates
 * - **Eventually consistent**: Payments eventually sync when network available
 * - **Graceful degradation**: Terminal works fine if sync fails (payments are already approved)
 *
 * **Lifecycle:**
 * 1. PaymentSyncScheduler.start() → Enqueues periodic work
 * 2. WorkManager triggers every 15 minutes (or on-demand via runNow())
 * 3. Worker claims a batch from PaymentQueueRepository (claimBatch — F-8, other workers can't take the same rows)
 * 4. Worker attempts each payment ONCE: SubirVentaGuardadaUseCase para ventas con pedido, RecordPaymentUseCase para las demás
 * 5. On success → markSynced() and continue to next payment
 * 6. On a TRANSIENT failure → release() with incremented retry count and the time it may go again (returns the
 *    row to PENDING, clears the claim)
 * 7. After MAX_RETRY_ATTEMPTS (10) transient attempts, each one after ITS pause (30 s, 1, 2, 4, 5… min: ≈ 32 min in all, no matter
 *    how many other sales ask for runs meanwhile) → Status becomes FAILED (manual review needed). Sólo cuentan los intentos que el SERVIDOR contestó
 *    (encargo 29ef3d, [nadieContesto]): un plazo vencido o no poder conectar no gasta intento durante
 *    [VENTANA_SIN_CONTAR_MS] (24 h) desde la venta, así que un corte del servidor no manda una venta a FAILED. Al volver el
 *    servidor, la pasada de reconexión ([PaymentSyncScheduler.alVolverElServidor]) revive las FAILED
 *    transitorias antes de reclamar la tanda.
 * 8. On a PERMANENT business failure (4xx) → markPermanentlyFailed() straight to FAILED
 *    with `permanent = true` (F-10) — NEVER release(): reconnecting doesn't fix a 4xx, and
 *    `resetAllFailed()` will never resurrect a row marked permanent
 * 9. Worker returns Result.success() to schedule next run
 *
 * **Error Handling** (classifySyncFailure — by HTTP status code, never by message text):
 * - HTTP 409 → Retryable. NO afirma que el pago quedara registrado: el reintento
 *   idempotente real responde 200 con el pago existente, nunca 409 (ver classifySyncFailure)
 * - HTTP 4xx, except 408/429 (client error) → markPermanentlyFailed(): FAILED immediately
 *   with `permanent = true` — won't fix itself, and resetAllFailed() excludes it (F-10)
 * - HTTP 5xx / 408 / 429 / network / unknown → Retryable: release back to PENDING;
 *   WorkManager (not this worker) decides when the next attempt happens
 *
 * **Usage:**
 * This worker is NOT called directly. Use PaymentSyncScheduler to manage it:
 * ```kotlin
 * PaymentSyncScheduler.start(context) // Start on login
 * PaymentSyncScheduler.stop(context)  // Stop on logout
 * ```
 *
 * **Example Flow:**
 * ```
 * 1. User pays $50.00 → Blumon approves → PaymentViewModel records to backend
 * 2. Backend network timeout → PaymentViewModel queues payment
 * 3. PaymentSyncWorker runs (15 min later) → Attempt 1: fails (network still down)
 *    → release() back to PENDING, retryCount=1 (no delay, no retry within this run)
 * 4. NetworkType.CONNECTED constraint fires once connectivity returns
 *    → PaymentSyncWorker runs again → Attempt 2: success → markSynced()
 * 5. Payment now visible in dashboard
 * ```
 *
 * **💸 Reembolsos (Fase 1, Task 8 — 2026-09-04):** la MISMA corrida drena después la cola de
 * reembolsos (`pending_refunds`), con el mismo contrato: reclamar con token, UN intento por
 * fila, y compare-and-swap al escribir. Van DESPUÉS de los cobros y aunque no haya cobros:
 * el `return` temprano de «no hay pagos» dejaba los reembolsos sin reproducir NUNCA.
 *
 * **World-Class References:**
 * - Square Terminal: OfflineSyncWorker with 3 retries
 * - Toast POS: PaymentQueueWorker with 15-min periodic sync
 * - Stripe Terminal: TransactionSyncService with exponential backoff
 */
@HiltWorker
class PaymentSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val paymentQueueRepository: PaymentQueueRepository,
    private val recordPaymentUseCase: RecordPaymentUseCase,
    private val paymentQueueStateManager: PaymentQueueStateManager,
    private val refundQueueRepository: RefundQueueRepository,
    /** Checkpoint 2 (E5): el 2xx del replay se aplica como VEREDICTO en la libreta ANTES de dar por consumida la fila. */
    private val paymentAttemptLedger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger,
    private val subirVentaGuardadaUseCase: SubirVentaGuardadaUseCase,
    private val shiftRepository: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository? = null,
    private val shiftReplayGate: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftReplayGate? = null,
    private val tableSyncCoordinator: com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator,
    /** Cola de fotos de comprobante y números de vinculación; último y con default porque las pruebas construyen por posición. */
    private val proofOfSaleQueueRepository: com.jaac.avoqado_tpv.features.verification.data.ProofOfSaleQueueRepository? = null,
    /** D2 (hz:0bf412ef:D2): para ver si la sesión de la terminal cambió durante un intento ([entroOtraSesion]). */
    private val secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage? = null,
    /** hz:ec8ddb18:D3: los «Pagar después» que se quedaron sin respuesta. No son dinero cobrado: ni caja ni intentos que gastar. */
    private val cuentasPorSubir: com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorSubir? = null,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        /**
         * Unique worker name for WorkManager.
         * Use this to enqueue/cancel work.
         */
        const val WORKER_NAME = "payment_sync_worker"

        // 🔴 F-10: NO local MAX_RETRY_ATTEMPTS constant here on purpose. The only caller
        // (the SyncOutcome.Permanent branch of syncPayment()) used to release() a row
        // straight to FAILED by claiming retryCount == MAX_RETRY_ATTEMPTS — replaced by
        // markPermanentlyFailedClaim(), which sets FAILED + permanent=true directly and
        // never touches retry_count. PendingPaymentEntity.MAX_RETRY_ATTEMPTS (10) remains
        // the single source of truth for transient-failure retry accounting (release()'s
        // CASE in PendingPaymentDao).

        /**
         * Maximum payments to process per worker run.
         * Prevents WorkManager 10-minute timeout when queue is large.
         * Remaining payments will be processed in the next periodic run (15 min).
         */
        private const val MAX_PAYMENTS_PER_RUN = 10

        /** Tope de reembolsos por corrida, por la misma razón que [MAX_PAYMENTS_PER_RUN]. */
        private const val MAX_REFUNDS_PER_RUN = 10

        /**
         * Encargo 29ef3d: mientras una venta tenga menos de esto, un intento sin respuesta ([nadieContesto]) no se cuenta.
         * Un corte del SERVIDOR dura minutos u horas; si una venta lleva un día entero sin que nadie le conteste, se vuelve
         * a contar para que llegue a revisión y el gerente recupere su salida («Efectivo: ya lo revisé») en vez de girar
         * para siempre (Codex r1).
         */
        internal const val VENTANA_SIN_CONTAR_MS = 24L * 60 * 60 * 1000
    }

    // Un 426 pide actualizar la terminal, incluso pasadas 24 h. No es un rechazo de esta venta.
    private suspend fun esperarActualizacion(payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment) {
        releaseClaim(payment, payment.retryCount, "Se reintenta al actualizar la terminal", PendingPaymentEntity.PAUSA_INICIAL_MS)
    }

    /** Plazo de gracia para cortes de red o cambio de sesión. */
    private fun noGastaIntento(
        payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment,
        sinRespuesta: Boolean,
    ): Boolean = sinRespuesta && System.currentTimeMillis() - payment.createdAt < VENTANA_SIN_CONTAR_MS

    /**
     * hz:1c2e2347:D6: la pasada que pide el aviso de conexión tras un corte corto de una caja. Manda aperturas, el efectivo de Mesas
     * (aparta el cierre) y cierres, en el orden de la pasada normal, y nada más: no reclama ventas ni devoluciones, así que no le cuenta
     * un intento a ninguna (Codex r3–r7 y Astra r6). Si el cierre espera una venta de su caja, la sube la pasada normal, como antes.
     * Corre con su propio nombre ([com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.CAJA_WORK_NAME]) y puede ir a la par de una
     * normal: la caja se reclama por fila y Mesas va con su candado, como dos pasadas normales.
     */
    private suspend fun pasadaSoloDeCaja(): Result = try {
        Timber.d("💾 [Payment Sync] Pasada sólo de caja tras un corte")
        var progreso = shiftRepository?.sincronizarAperturasLocales() ?: 0
        val mesas = tableSyncCoordinator.replayCurrentVenueBatch()
        if (mesas.resolved > 0) shiftRepository?.avisarCobrosSubidos()
        progreso += shiftRepository?.sincronizarCierresLocales() ?: 0
        cuentasPorSubir?.subir()
        // Codex r8 #2: si avanzó y quedan (la apertura B esperaba el cierre A, o Mesas llenó su lote), otra pasada sólo de caja,
        // con la misma regla que la pasada normal.
        if ((mesas.resolved > 0 && mesas.moreAfterLimit) || (progreso > 0 && shiftRepository?.haySesionesPorReproducir() == true)) {
            com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.encolarPasadaDeCaja(applicationContext)
        }
        Result.success()
    } catch (e: CancellationException) {
        throw e // la caja se suelta sola en ShiftRepository (00cb6685, 393be14a); aquí no se reclamó nada más
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Payment Sync] La pasada sólo de caja falló; la sube la siguiente pasada")
        Result.success()
    }

    /**
     * hz:1122f93f:D4: ¿hay alguien adentro? Sin sesión el SERVIDOR sólo contesta 401, y cada uno gastaba un intento: a los ~32 min un cobro
     * guardado quedaba FAILED y entrar con PIN ya no lo movía. Si no se pudo leer, se intenta como siempre. Los reembolsos no lo necesitan:
     * nunca se detienen por intentos (`PendingRefundDao.release`).
     */
    private fun haySesion(): Boolean = runCatching { secureStorage == null || secureStorage?.getToken() != null }.getOrDefault(true)

    /** La sesión de la terminal (su refresh token, que renovar no cambia); null si no hay o no se pudo leer. */
    private fun sesionDeLaTerminal(): String? = runCatching { secureStorage?.getRefreshToken() }.getOrNull()

    /**
     * D2 (hz:0bf412ef:D2): ¿la subida de una venta guardada falló con un 401 porque en medio ENTRÓ otra sesión (el checador,
     * «Cambiar usuario»)? Desde D19 el `TokenAuthenticator` no renueva ni reenvía esa petición: el 401 no dice nada de la
     * venta y, como [nadieContesto], no se cuenta (con el mismo tope de [VENTANA_SIN_CONTAR_MS]). La siguiente pasada sube
     * con la sesión nueva. Si la sesión se BORRÓ y nadie entró (renovación rechazada, salir) sí cuenta, como antes (Codex r1
     * #1: ese 401 pudo ser de la misma sesión). La venta rápida no lo necesita: `RecordPaymentUseCase` ya reintenta dentro de
     * la pasada y su segundo intento sale con la sesión nueva (Codex r1 #3 #4).
     */
    private fun entroOtraSesion(fue401: Boolean, sesionAntes: String?): Boolean {
        if (secureStorage == null || !fue401) return false
        val despues = sesionDeLaTerminal() ?: return false
        return despues != sesionAntes
    }

    /**
     * Execute payment sync task
     *
     * **Return Values:**
     * - Result.success() → All pending payments processed (even if some failed)
     * - Result.retry() → Worker crashed, WorkManager should retry
     * - Result.failure() → Permanent failure (e.g., terminal not activated)
     *
     * **Retry Policy:**
     * This worker ALWAYS returns Result.success() to continue periodic runs.
     * Each payment gets exactly ONE attempt per call to doWork() (F-9) — the retry
     * cadence across attempts is owned by WorkManager (15-min periodic run + the
     * NetworkType.CONNECTED constraint), never by a loop/delay() in this worker.
     *
     * **Important:** Unlike HeartbeatWorker, this worker processes ALL pending payments
     * in a single run. It doesn't stop at the first failure — `markSyncedChecked` /
     * `releaseClaim` / `markPermanentlyFailedClaim` and the repository writes underneath
     * them (`markSynced`, `release`, `markPermanentlyFailed`) all catch internally and
     * return `0` on error, so one payment's write failing (disk full, DB closed
     * mid-teardown) can't throw out of the `for (payment in batch)` loop
     * and abandon the rest of an already-claimed, already-charged batch (F-9, Fix round 1
     * — `release()` used to be the one write in `PaymentQueueRepositoryImpl` without a
     * try/catch, unlike its siblings).
     */
    override suspend fun doWork(): Result {
        // D7: filas que esta pasada reclamó y todavía no resuelve. Si el worker sale antes
        // (WorkManager lo detiene porque la red «validada» parpadeó al reconectar, o una
        // excepción lo tumba), se sueltan aquí; antes esperaban STALE_CLAIM_MS (15 min).
        var sinTerminar: List<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment> = emptyList()
        if (inputData.getBoolean(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.SOLO_CAJA, false)) return pasadaSoloDeCaja()
        return try {
            Timber.d("💾 [Payment Sync] Worker started")

            // Encargo 29ef3d: la pasada que pide la reconexión revive PRIMERO las ventas FAILED transitorias (nunca las
            // `permanent`). Antes lo hacía el Inicio en otra corrutina, DESPUÉS de pedir esta pasada: la tanda se reclamaba
            // sin ellas y esperaban el periódico de 15 min. Un fallo aquí no detiene la pasada: lo pendiente sube igual.
            if (inputData.getBoolean(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.REVIVIR_FALLIDAS, false)) {
                try {
                    paymentQueueRepository.adelantarCitas() // hz:ee73fffa:D1: volvió el SERVIDOR, las pendientes tampoco esperan su hora
                    val revividas = paymentQueueRepository.resetAllFailed()
                    if (revividas > 0) Timber.i("💳 [Payment Sync] Volvió el servidor: $revividas ventas FAILED vuelven a la fila")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "⚠️ [Payment Sync] No se pudieron revivir las ventas FAILED; sigue la pasada")
                }
            }

            // hz:ee73fffa:D1: la pasada que pide el aviso de conexión cuando una venta ya puede subir: sólo ventas y el cierre que las espera.
            val soloVentas = inputData.getBoolean(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.SOLO_VENTAS, false)
            var sessionProgress = if (soloVentas) 0 else shiftRepository?.sincronizarAperturasLocales() ?: 0
            val tableProgress = if (soloVentas) null else tableSyncCoordinator.replayCurrentVenueBatch()
            if (!soloVentas) shiftRepository?.consultarCriptosPendientes()
            var paymentProgress = 0

            // Reclamar la tanda: otro worker corriendo en paralelo NO puede tomar estas filas.
            // NonCancellable: si WorkManager cancela justo cuando Room ya confirmó el reclamo, un
            // withContext cancelable tira el resultado y nadie sabría qué filas soltar (Codex r1,
            // hallazgo 1). La cancelación se nota en la siguiente suspensión, con la lista ya guardada.
            // Sin sesión no se reclama ninguno: esperan enteros a que alguien ponga su PIN (hz:1122f93f:D4).
            val batch = if (!haySesion()) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                paymentQueueRepository.claimBatch(MAX_PAYMENTS_PER_RUN)
            }
            sinTerminar = batch

            if (batch.isEmpty()) {
                // 🔴 Ya NO se hace `return` aquí: los reembolsos se drenan abajo aunque no haya
                // cobros pendientes. Con el `return` temprano, una cola con sólo reembolsos no se
                // reproducía nunca.
                Timber.d("✅ [Payment Sync] No hay pagos pendientes por sincronizar")
            } else {
                Timber.i("🔄 [Payment Sync] ${batch.size} pagos reclamados para sincronizar")

                // Process each payment independently (one failure doesn't block others)
                var successCount = 0
                var failedCount = 0

                for ((i, payment) in batch.withIndex()) {
                    val success = syncPayment(payment)
                    // Sin suspensión entre el return de syncPayment y esta línea: una
                    // cancelación nunca deja fuera de la lista una fila sin resolver.
                    sinTerminar = batch.subList(i + 1, batch.size)
                    if (success) {
                        successCount++
                        paymentProgress++
                    } else {
                        failedCount++
                    }
                }

                // Log summary
                Timber.i(
                    "✅ [Payment Sync] Worker completed | " +
                            "success=$successCount | failed=$failedCount | batch=${batch.size}"
                )
            }

            if (paymentProgress > 0 || (tableProgress != null && tableProgress.resolved > 0)) shiftRepository?.avisarCobrosSubidos()

            // 💸 Los reembolsos van DESPUÉS de los cobros: un reembolso apunta al pago original
            // por su id de servidor, así que primero tiene que existir el pago allá.
            if (!soloVentas) drainRefunds()
            // La de ventas también los mira si alguna sólo pasó a revisión: ésa ya no detiene su cierre (Codex r2 #2).
            if (!soloVentas || batch.isNotEmpty()) sessionProgress += shiftRepository?.sincronizarCierresLocales() ?: 0
            if (!soloVentas) cuentasPorSubir?.subir() // después de todo el dinero: crear un fiado no mueve la caja
            // 📸 Las fotos de comprobante van al final de todo (también después de los cierres de caja): cuelgan de un pago que
            // ya tiene que existir en el servidor, y una subida lenta a Firebase no debe retrasar el dinero.
            val moreProofs = !soloVentas && drainProofOfSale()
            // También si sólo subieron ventas: el cierre que las esperaba pudo recibir un 503 y detiene a la caja siguiente (Codex r3 #1).
            val quedanCajas = (sessionProgress > 0 || paymentProgress > 0) && shiftRepository?.haySesionesPorReproducir() == true
            if (soloVentas) {
                // Sigue siendo sólo de ventas y caja (Codex r1 #5): las ventas que queden las pide la siguiente respuesta del SERVIDOR (30 s).
                if (quedanCajas) com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.encolarPasadaDeCaja(applicationContext)
            } else if ((tableProgress != null && tableProgress.resolved > 0 && tableProgress.moreAfterLimit) ||
                (paymentProgress > 0 && batch.size == MAX_PAYMENTS_PER_RUN && paymentQueueRepository.getPendingCount() > 0) ||
                quedanCajas || moreProofs) {
                com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.continuarDespuesDeEstaPasada(applicationContext)
            }

            // 🔴 Avisar al banner (bug real 2026-08-07): el contador de
            // "pagos pendientes" es un StateFlow de push manual
            // (PaymentQueueStateManager) — el boton de reintentar lo refresca al
            // RESETEAR, pero nadie lo refrescaba cuando la tanda TERMINABA. Los 2
            // pagos atorados sincronizaron (success=2) y el banner siguio diciendo
            // "2 pagos pendientes" hasta reiniciar la app: el cajero reintenta un
            // trabajo ya hecho. Refrescar aqui cierra el ciclo con la verdad de Room.
            // En try/catch propio: un fallo al CONTAR jamas puede tirar el worker —
            // los pagos de esta tanda YA se procesaron.
            // 💸 Se refresca SIEMPRE, también cuando sólo hubo reembolsos (auditoría de Codex F10): un
            // reembolso atorado era invisible hasta intentar cerrar el turno.
            try {
                val pending = paymentQueueRepository.getPendingCount()
                val failed = paymentQueueRepository.getFailedCount()
                val pendingRefunds = refundQueueRepository.getPendingCount()
                val failedRefunds = refundQueueRepository.getFailedCount()
                paymentQueueStateManager.refreshCounts(pending, failed, pendingRefunds, failedRefunds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "⚠️ [Payment Sync] No se pudieron refrescar los conteos del banner")
            }

            // ALWAYS return success to continue periodic runs
            // Even if some payments failed, we want the worker to run again in 15 minutes
            Result.success()
        } catch (e: CancellationException) {
            // Worker detenido (WorkManager: la red dejó de estar validada, límite de tiempo):
            // no es un intento fallido, así que no cuenta.
            soltarSinTerminar(sinTerminar, contarIntentoDeLaPrimera = false)
            throw e
        } catch (e: Exception) {
            // Unexpected error (e.g., database crash). La fila en curso sí cuenta el intento:
            // si revienta siempre igual, llega a FAILED y la ve una persona en vez de girar.
            Timber.e(e, "💥 [Payment Sync] Worker crashed, will retry")
            soltarSinTerminar(sinTerminar, contarIntentoDeLaPrimera = true)
            Result.retry()
        }
    }

    /**
     * D7: regresa a PENDING las filas que esta pasada reclamó y no resolvió, para que la
     * siguiente (WorkManager la vuelve a correr al volver la red) las tome de inmediato.
     *
     * Es seguro soltarlas: el worker que las tenía ya no escribe nada más (está saliendo), cada
     * `release` es compare-and-swap por su token (si ya se marcó o la reclamó otro, 0 filas), y
     * si el envío en vuelo sí llegó al SERVIDOR, el reenvío lleva la MISMA llave de idempotencia
     * (`@@unique([venueId, idempotencyKey])` en Payment): es lo mismo que pasaba al vencer
     * STALE_CLAIM_MS, sólo que sin esperar 15 min. `NonCancellable` porque en una corrutina ya
     * cancelada el `withContext(Dispatchers.IO)` del repositorio no correría.
     *
     * Si el PROCESO muere, nadie llega aquí: esa fila la sigue recuperando el barrido de 15 min.
     */
    private suspend fun soltarSinTerminar(
        filas: List<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment>,
        contarIntentoDeLaPrimera: Boolean,
    ) {
        if (filas.isEmpty()) return
        Timber.w("⏸️ [Payment Sync] El worker salió antes de terminar: se sueltan ${filas.size} ventas para la siguiente pasada")
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            filas.forEachIndexed { i, payment ->
                val intentos = if (contarIntentoDeLaPrimera && i == 0) payment.retryCount + 1 else payment.retryCount
                releaseClaim(payment, intentos, "La sincronización se detuvo antes de terminar; se reintenta",
                    esperaMs = if (intentos > payment.retryCount) PendingPaymentEntity.pausaMs(intentos) else 0)
            }
        }
    }

    /**
     * Intenta registrar UN pago, UNA vez (F-9 — sin loop ni delay() dentro del worker).
     *
     * El retry NO vive aquí: el constraint NetworkType.CONNECTED hace que WorkManager
     * dispare al volver la red, y el periódico de 15 min es la garantía de fondo. Un loop
     * con backoff interno sumaba hasta ~40 min por tanda (10 pagos x 10 intentos x hasta
     * 30s) contra el límite de ejecución de WorkManager (~10 min): se moría a media tanda
     * dejando `retry_count` inflado, y pagos buenos acababan en FAILED. Ver spec §4.2 F-9.
     *
     * Tanto un `Result.failure` devuelto por [recordPaymentUseCase] como una excepción que
     * se le escape terminan en el MISMO camino: se normalizan a `Result.failure` y pasan
     * por [classifySyncFailure] una sola vez. Ante la duda, [classifySyncFailure] clasifica
     * Retryable — la fila vuelve a PENDING (claim liberado) y el siguiente disparo
     * (periódico o NetworkType.CONNECTED) reintenta; nunca un loop ni un delay() locales.
     *
     * `CancellationException` se repropaga sin tocar la fila aquí: la suelta `doWork()` al
     * salir ([soltarSinTerminar], D7), sin contarla como intento. Sólo si el proceso muere la
     * recupera el barrido de stale-claim (`STALE_CLAIM_MS`).
     *
     * @param payment Queued payment to sync
     * @return true si quedó sincronizado (o el backend ya lo tenía), false si no
     */
    private suspend fun syncPayment(payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment): Boolean {
        if (payment.shiftMembership == "MANAGED") {
            try {
                (shiftReplayGate ?: throw com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException())
                    .reference(payment.toPaymentContext(), payment.referenceNumber)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (waiting: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException) {
                // La que espera su apertura ni se reclama; aquí llega la que no es de esta sesión o contradice su caja (hz:ee73fffa:D1).
                // Pausa corta: al volver a entrar, sube en ≤ 1 min; mientras tanto no llama al SERVIDOR (Codex r1 #2).
                releaseClaim(payment, payment.retryCount, waiting.message ?: "La venta espera su caja.", PendingPaymentEntity.PAUSA_INICIAL_MS)
                return false
              }
        }
        if (payment.orderRequestJson == null) {
            return registrarYClasificar(payment, payment.toPaymentContext(), permitirCaidaAVentaRapida = true)
        }

        // Su pedido y su pago van juntos; un 404 nunca autoriza convertirlos en una venta rápida sin artículos.
        val sesionAntes = sesionDeLaTerminal()
        val subida = try {
            subirVentaGuardadaUseCase.subir(payment)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SubirVentaGuardadaUseCase.Subida(
                classifySyncFailure(e), sinRespuesta = nadieContesto(e),
                codigoHttp = (e as? BackendHttpException)?.statusCode,
            )
        }
        return when (val outcome = subida.desenlace) {
            is SyncOutcome.Synced -> {
                subida.recibo?.let { paymentQueueRepository.recordarRecibo(payment.idempotencyKey, it) } // hz:6e9bf65f:D12
                markSyncedChecked(payment)
            }
            is SyncOutcome.Permanent -> {
                markPermanentlyFailedClaim(payment, outcome.reason)
                false
            }
            is SyncOutcome.Retryable -> {
                // Encargo 29ef3d: sin respuesta del servidor no se gasta intento (un corte largo no la manda a FAILED).
                if (subida.codigoHttp == 426) {
                    esperarActualizacion(payment)
                } else if (noGastaIntento(payment, subida.sinRespuesta || entroOtraSesion(subida.rechazoDeSesion, sesionAntes))) {
                    releaseClaim(payment, payment.retryCount, "El servidor no contestó o cambió la sesión; se reintenta sin contar el intento",
                        PendingPaymentEntity.PAUSA_INICIAL_MS)
                } else {
                    releaseClaim(payment, payment.retryCount + 1, "No se pudo subir la venta guardada; se reintenta")
                }
                false
            }
        }
    }

    /**
     * Registra [context] y clasifica el desenlace. Recursiva **una sola vez**, y sólo por el
     * camino de [esOrdenQueYaNoExiste]: el segundo intento entra con
     * `permitirCaidaAVentaRapida = false`, así que no puede haber bucle.
     */
    private suspend fun registrarYClasificar(
        payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment,
        context: PaymentContext,
        permitirCaidaAVentaRapida: Boolean,
        /** El intento anterior de ESTA pasada ya tuvo respuesta (el 404 de la orden): la pasada cuenta (Codex r2). */
        huboRespuestaAntes: Boolean = false,
    ): Boolean {
        Timber.d("🔄 [Payment Sync] Syncing payment | ref=${payment.referenceNumber} | queueId=${payment.queueId}")

        val result = try {
            recordPaymentUseCase(
                context = context,
                cardDetails = payment.toCardDetails(),
                authorizationNumber = payment.authorizationNumber ?: "",
                referenceNumber = payment.referenceNumber,
                alreadyQueued = true,
            )
        } catch (e: CancellationException) {
            throw e // Worker cancelado — no tocar la fila aquí: la suelta doWork() al salir (D7)
        } catch (e: Exception) {
            // Excepción inesperada (no un Result.failure) — se normaliza para pasar por el
            // mismo clasificador que un fallo devuelto normalmente. Ver KDoc arriba.
            // 🔴 kotlin.Result CALIFICADO A PROPÓSITO: dentro de una clase que extiende
            // CoroutineWorker, el `Result` sin calificar resuelve al `Result` ANIDADO de
            // ListenableWorker (androidx.work), no al de Kotlin — error de tipos silencioso
            // en compilación (esperaba `Data`, no `Throwable`).
            Timber.e(e, "💥 [Payment Sync] Excepción inesperada al sincronizar | ref=${payment.referenceNumber}")
            kotlin.Result.failure(e)
        }

        if (result.isSuccess) {
            Timber.i(
                "✅ [Payment Sync] Payment synced successfully | " +
                        "ref=${payment.referenceNumber} | queueId=${payment.queueId}"
            )
            // Checkpoint 2 (E5, Codex v3 cambio 4): el 2xx puede ser una EVIDENCIA (segunda captura, colisión) y la libreta
            // tiene que saberlo ANTES de que esta fila desaparezca — S6 no puede recuperar un intento sin vínculo S1, así
            // que este 2xx es su único canal. Si el veredicto NO quedó durable y la libreta tiene fila, la cola se conserva
            // reintentable con la MISMA llave (el REST es idempotente; nunca se vuelve al SDK). Una cola anterior a la
            // libreta (sin fila) sigue siendo no-op.
            if (!veredictoDurableEnLaLibreta(payment, context, result.getOrThrow())) {
                releaseClaim(payment, payment.retryCount + 1, "El veredicto del servidor no quedó guardado en la libreta; se reintenta")
                return false
            }
            paymentQueueRepository.recordarRecibo(payment.idempotencyKey, result.getOrThrow()) // hz:6e9bf65f:D12
            return markSyncedChecked(payment)
        }

        // 🔴 F-6: clasificar por código HTTP, NUNCA por texto del mensaje.
        // Antes: errorMessage.contains("409") — un reference number como
        // "000000409231" contiene "409" y marcaba como SUCCESS una venta que
        // nunca llegó al backend. Ver SyncOutcome.kt / BackendHttpException.kt.
        return when (val outcome = classifySyncFailure(result.exceptionOrNull())) {
            is SyncOutcome.Synced -> {
                Timber.i(
                    "✅ [Payment Sync] El backend ya tenía el pago (409) | ref=%s",
                    payment.referenceNumber,
                )
                markSyncedChecked(payment)
            }

            is SyncOutcome.Permanent -> {
                // 🔴 La orden ya no existe (borrada, migrada, de otro venue) — auditoría Codex,
                // 2026-09-07. Hasta el 7-sep una fila Blumon con `orderId` se reproducía como venta
                // FAST y el cobro SIEMPRE quedaba registrado; desde que vuelve a SU orden, ese mismo
                // 404 la mata para siempre (`permanent = true`, que sólo un tap manual revierte) —
                // incluso a un cobro de TARJETA ya capturado, o sea dinero que salió del cliente y
                // no existe en Avoqado. Se reintenta UNA vez como venta rápida, con la MISMA llave
                // de idempotencia y la MISMA referencia: el saldo queda registrado y lo único que
                // se pierde es el vínculo con una orden que ya no está.
                if (permitirCaidaAVentaRapida && esOrdenQueYaNoExiste(payment, context, result.exceptionOrNull())) {
                    Timber.w(
                        "⚠️ [Payment Sync] orden no encontrada al reproducir: se registró como venta rápida | " +
                            "ref=%s | orderId=%s",
                        payment.referenceNumber,
                        payment.orderId,
                    )
                    return registrarYClasificar(
                        payment,
                        payment.copy(orderId = null, orderNumber = null).toPaymentContext(),
                        permitirCaidaAVentaRapida = false,
                        huboRespuestaAntes = true,
                    )
                }
                Timber.e(
                    "❌ [Payment Sync] Error permanente (no se reintenta) | ref=%s | %s",
                    payment.referenceNumber,
                    outcome.reason,
                )
                // F-10: FAILED + permanent=true, NUNCA release() — un 4xx no se arregla
                // reintentando, y release() habría vuelto la fila PENDING-resucitable
                // en cada reconexión. Ver markPermanentlyFailedClaim().
                markPermanentlyFailedClaim(payment, error = outcome.reason)
                false
            }

            is SyncOutcome.Retryable -> {
                // 🩹 Fix round 1: el mensaje real de la excepción, NO
                // outcome.toString() — en un `data object` eso es literalmente
                // el string "Retryable", perdiendo la razón real del fallo que
                // last_error necesita para revisión manual.
                val transientError = result.exceptionOrNull()?.message ?: "error transitorio"
                Timber.w(
                    "⚠️ [Payment Sync] Fallo transitorio | ref=%s | %s",
                    payment.referenceNumber,
                    transientError,
                )
                // Encargo 29ef3d: un intento en el que NADIE contestó (plazo vencido, no se pudo conectar) no dice nada
                // de esta venta y no se cuenta (hasta VENTANA_SIN_CONTAR_MS). En un corte largo del SERVIDOR cada venta encolada despierta
                // una pasada; contándolas, a las 10 una venta en efectivo quedaba FAILED y ya no subía sola. Sólo una
                // respuesta real (500, 429, 401…) acerca la fila a revisión.
                val sinRespuesta = !huboRespuestaAntes && nadieContesto(result.exceptionOrNull())
                if ((result.exceptionOrNull() as? BackendHttpException)?.statusCode == 426) {
                    esperarActualizacion(payment)
                } else if (noGastaIntento(payment, sinRespuesta)) {
                    releaseClaim(payment, payment.retryCount, transientError, PendingPaymentEntity.PAUSA_INICIAL_MS)
                } else {
                    releaseClaim(payment, payment.retryCount + 1, transientError)
                }
                false
            }
        }
    }

    /**
     * ¿El 404 que acabamos de recibir es «la orden ya no existe» sobre un cobro de ORDEN?
     *
     * Las CUATRO condiciones importan:
     * - el contexto que se mandó era [PaymentContext.OrderPayment] (un pago rápido no tiene
     *   orden que perder, y volver a mandarlo sería el mismo intento otra vez);
     * - la fila NO es de AngelPay — su replay de orden es el comportamiento de siempre y no se
     *   toca (su contexto tampoco es `OrderPayment`, así que esto es cinturón y tirantes);
     * - el código es **404** exacto. Un 400 (payload mal formado) o un 422 (regla de negocio,
     *   p.ej. orden ya cerrada) NO se arreglan quitando la orden: ahí sí es permanente;
     * - 🔴 y el servidor dijo **`ORDER_NOT_FOUND`**. Aceptar CUALQUIER 404 era el P1 nuevo de la
     *   2ª auditoría de Codex (2026-09-07): el mismo endpoint contesta 404 con «Venue or Order
     *   not found» cuando el venue es otro o la ruta cambió, y convertir ESO en venta rápida
     *   deja una orden VIVA sin cobro — que es exactamente la puerta al doble cobro humano
     *   (otra terminal la ve sin pagar y la vuelve a cobrar). Sin código, la fila queda
     *   permanente y la revisa una persona: ruidoso se arregla, silencioso no.
     *
     * Los DOS códigos que el servidor distingue en este 404, y qué hace el worker con cada uno:
     * - **`ORDER_NOT_FOUND`** — la orden no existe en ninguna parte (borrada, migrada) ⇒ se
     *   reproduce UNA sola vez como **venta rápida**, con la MISMA `idempotencyKey` y la MISMA
     *   referencia: el dinero queda registrado y lo único que se pierde es el vínculo con una
     *   orden que ya no está.
     * - **`ORDER_NOT_IN_VENUE`** — la orden SÍ existe, pero en otra sucursal ⇒ **permanente**,
     *   revisión humana. Convertirla en venta suelta dejaría esa orden VIVA sin cobro y otra
     *   terminal la volvería a cobrar: el doble cobro humano que esta guardia existe para evitar.
     * - Cualquier **otro** código, o **ninguno** (servidor viejo, cuerpo vacío, HTML de un proxy)
     *   ⇒ permanente, por lo mismo: sin que el servidor lo diga, nadie puede afirmar la causa.
     */
    private fun esOrdenQueYaNoExiste(
        payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment,
        context: PaymentContext,
        error: Throwable?,
    ): Boolean = context is PaymentContext.OrderPayment &&
        payment.processor != ProcessorType.ANGELPAY &&
        error is BackendHttpException &&
        error.statusCode == 404 &&
        error.errorCode == CODIGO_ORDEN_INEXISTENTE

    /**
     * Marca la fila como SUCCESS — compare-and-swap con el `claimToken` que trae [payment]
     * (F-8, Fix round 1). Si otro worker ya reclamó esta fila (se puso stale y alguien más
     * la tomó), la escritura afecta 0 filas: el backend YA tiene el pago — eso no cambia —
     * solo perdimos la carrera por el bookkeeping local. NUNCA reintentar el write en ese
     * caso; quien tenga el claim vigente resolverá su propio intento por su cuenta.
     */
    private suspend fun markSyncedChecked(payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment): Boolean {
        val affected = paymentQueueRepository.markSynced(payment.queueId, payment.claimToken.orEmpty())
        if (affected == 0) {
            Timber.w(
                "⚠️ [Payment Sync] markSynced() no afectó filas | ref=%s | queueId=%d | " +
                    "no se confirmó el cierre local; el backend ya confirmó el pago",
                payment.referenceNumber,
                payment.queueId,
            )
        }
        return affected > 0
    }

    /**
     * Suelta el claim de [payment] — compare-and-swap con su `claimToken` (F-8, Fix round 1).
     * Si otro worker ya reclamó esta fila (stale-claim), la escritura afecta 0 filas y esta
     * llamada es un no-op seguro: soltar/reintentar aquí le borraría el claim vigente al otro
     * worker mientras sigue registrando el mismo pago — exactamente el doble-registro que F-8
     * existe para evitar.
     */
    /** true si la libreta no tiene fila para la llave (nada que aplicar) o el veredicto quedó durable; false si falló. */
    private suspend fun veredictoDurableEnLaLibreta(
        payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment,
        context: PaymentContext,
        receipt: com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt,
    ): Boolean {
        val attemptId = payment.idempotencyKey ?: return true
        val requestId = (context as? PaymentContext.AngelPayPayment)?.terminalPaymentRequestId
        val veredicto = com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento.desdeRecibo(
            venueId = payment.venueId, attemptId = attemptId, requestId = requestId, receipt = receipt,
        )
        val r = paymentAttemptLedger.aplicarVeredictoDelServidor(veredicto).getOrElse { return false }
        // Codex (código, P1-2): «el DAO contestó» no es «quedó durable». Sólo APLICADO/GUARDADO_SIN_LIBERAR escriben `server_*`;
        // SIN_FILA (cola anterior a la libreta) y FUERA_DE_ALCANCE (Blumon/PAX, devolución, heredada) siguen el camino de
        // antes del checkpoint; un RECHAZO no guardó nada y la fila se conserva reintentable con la MISMA llave (H.3/E5).
        return when (r.decision) {
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.APLICADO -> true
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.GUARDADO_SIN_LIBERAR -> {
                Timber.e("🚨 [Payment Sync] el servidor conserva %s como %s: la libreta lo guarda como evidencia | ref=%s",
                    receipt.paymentId, receipt.veredictoDelServidor, payment.referenceNumber)
                true
            }
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.SIN_FILA,
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.FUERA_DE_ALCANCE -> true
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.RECHAZADO_PERTENENCIA,
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.RECHAZADO_OTRO_PAYMENT,
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.RECHAZADO_DATOS_DISTINTOS -> {
                Timber.e("🚨 [Payment Sync] la libreta RECHAZÓ el veredicto del 2xx (%s): nada quedó durable, la fila sigue reintentable | ref=%s paymentId=%s",
                    r.decision, payment.referenceNumber, receipt.paymentId)
                false
            }
        }
    }

    private suspend fun releaseClaim(
        payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment,
        retryCount: Int,
        error: String,
        /** Su cita (hz:ee73fffa:D1): cuánto falta para que vuelva a subir. Por defecto, la pausa de un intento que contó. */
        esperaMs: Long = PendingPaymentEntity.pausaMs(retryCount),
    ) {
        val affected = paymentQueueRepository.release(
            queueId = payment.queueId,
            token = payment.claimToken.orEmpty(),
            retryCount = retryCount,
            error = error,
            esperaMs = esperaMs,
        )
        // Encargo 29ef3d: cuántos intentos lleva la venta al soltarla; sólo si el CAS sí la escribió (Codex r1).
        if (affected == 1) {
            val tope = PendingPaymentEntity.MAX_RETRY_ATTEMPTS
            Timber.i(
                "🔁 [Payment Sync] %s | ref=%s | intentos=%d/%d (antes %d) | vuelve en %d s | %s",
                if (retryCount >= tope) "Pasa a revisión (FAILED)" else "Vuelve a la fila (PENDING)",
                payment.referenceNumber,
                retryCount,
                tope,
                payment.retryCount,
                esperaMs / 1000,
                error,
            )
        }
        if (affected == 0) {
            Timber.w(
                "⚠️ [Payment Sync] release() no afectó filas | ref=%s | queueId=%d | " +
                    "otro worker ya reclamó esta fila, no se reintenta el write",
                payment.referenceNumber,
                payment.queueId,
            )
        }
    }

    /**
     * Marca [payment] como fallo de negocio PERMANENTE (F-10) — compare-and-swap con su
     * `claimToken` (F-8, Fix round 1), mismo patrón que [markSyncedChecked]/[releaseClaim].
     * A diferencia de [releaseClaim], la fila NUNCA vuelve a PENDING: pasa directo a FAILED
     * con `permanent = true`, así `resetAllFailed()` no la resucita en cada reconexión — un
     * 4xx (orden no encontrada, venue inactivo, etc.) no se arregla solo reintentando.
     *
     * Si otro worker ya reclamó esta fila (stale-claim), la escritura afecta 0 filas y es
     * un no-op seguro — igual razón que sus hermanos: el backend YA rechazó este pago de
     * forma permanente, eso no cambia; solo perdimos la carrera por el bookkeeping local.
     */
    private suspend fun markPermanentlyFailedClaim(
        payment: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment,
        error: String,
    ) {
        val affected = paymentQueueRepository.markPermanentlyFailed(
            queueId = payment.queueId,
            token = payment.claimToken.orEmpty(),
            error = error,
        )
        if (affected == 0) {
            Timber.w(
                "⚠️ [Payment Sync] markPermanentlyFailed() no afectó filas | ref=%s | queueId=%d | " +
                    "otro worker ya reclamó esta fila, no se reintenta el write",
                payment.referenceNumber,
                payment.queueId,
            )
        }
    }

    /**
     * 📸 Cola de fotos/números de comprobante. Su fallo nunca tumba al worker (cada fila ya se aísla adentro).
     * @return true si quedó una tanda llena con avance: hay que encadenar otra pasada.
     */
    private suspend fun drainProofOfSale(): Boolean = try {
        proofOfSaleQueueRepository?.drain() ?: false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "📸 [Proof Sync] No se pudo drenar la cola de comprobantes")
        false
    }

    // ─── 💸 Reembolsos (Fase 1, Task 8) ──────────────────────────────────────────

    /**
     * Drena la cola de REEMBOLSOS con el mismo contrato que los cobros: reclamar con token, UN
     * intento por fila por corrida, y compare-and-swap con ese token al escribir.
     *
     * 🔴 Un fallo al reclamar o al escribir una fila NUNCA se propaga: tumbar el worker aquí
     * dejaría el resto de una tanda ya reclamada —dinero que YA se devolvió— esperando a que
     * caduque su lease. Cada fila se aísla en su propio try/catch (salvo cancelación).
     */
    private suspend fun drainRefunds() {
        val refunds = try {
            // D15: como el reclamo de cobros (D7), para no perder la lista si la cancelación llega justo al confirmarse.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { refundQueueRepository.claimBatch(MAX_REFUNDS_PER_RUN) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "💸 [Refund Sync] No se pudo reclamar la cola de reembolsos")
            return
        }
        if (refunds.isEmpty()) {
            Timber.d("💸 [Refund Sync] Sin reembolsos pendientes")
            return
        }
        Timber.i("💸 [Refund Sync] ${refunds.size} reembolsos reclamados para registrar")

        var successCount = 0
        var failedCount = 0
        // D15: un reembolso detenido a media tanda también se suelta (sin contar intento), como los cobros (D7). Ya es
        // seguro: desde el D1 del SERVIDOR (10a3d87d7, en producción el 13-nov) el reembolso vuelve a buscar su llave bajo
        // el candado, así que un reenvío simultáneo devuelve el mismo reembolso en vez de un 400 «sin saldo».
        for ((i, refund) in refunds.withIndex()) {
            val ok = try {
                syncRefund(refund)
            } catch (e: CancellationException) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    refunds.drop(i).forEach {
                        runCatching { refundQueueRepository.release(it.idempotencyKey, it.claimToken.orEmpty(), it.retryCount,
                            "La sincronización se detuvo antes de terminar; se reintenta") }
                    }
                }
                throw e
            } catch (e: Exception) {
                Timber.e(e, "💸 [Refund Sync] Fallo inesperado en una fila | key=${refund.idempotencyKey}")
                false
            }
            if (ok) successCount++ else failedCount++
        }
        Timber.i("💸 [Refund Sync] Worker completed | success=$successCount | failed=$failedCount | batch=${refunds.size}")
    }

    /**
     * Reproduce UN reembolso, UNA vez. El repositorio manda la MISMA llave, monto y datos del SDK
     * que se guardaron, y clasifica con `classifySyncFailure` (nunca por texto).
     *
     * `Retryable` vuelve a PENDING con `retry_count + 1` (la DAO lo pasa a FAILED al llegar a
     * `MAX_RETRY_ATTEMPTS`); `Permanent` va directo a FAILED + `permanent = true` y bloquea el
     * cierre de turno hasta que alguien lo reconozca. Cero filas afectadas = otro worker se
     * quedó con el claim: no se reintenta el write.
     */
    private suspend fun syncRefund(refund: QueuedRefund): Boolean {
        val token = refund.claimToken.orEmpty()
        Timber.d("💸 [Refund Sync] Reproduciendo | key=${refund.idempotencyKey} | intento=${refund.retryCount + 1}")
        return when (val outcome = refundQueueRepository.replay(refund)) {
            is SyncOutcome.Synced -> {
                val affected = refundQueueRepository.markSuccess(refund.idempotencyKey, token)
                if (affected == 0) Timber.w("💸 [Refund Sync] markSuccess() no afectó filas (otro worker tiene el claim) | key=${refund.idempotencyKey}")
                true
            }

            is SyncOutcome.Permanent -> {
                Timber.e("💸 [Refund Sync] Rechazo PERMANENTE del servidor | key=${refund.idempotencyKey} | ${outcome.reason}")
                val affected = refundQueueRepository.markPermanentlyFailed(refund.idempotencyKey, token, outcome.reason)
                if (affected == 0) Timber.w("💸 [Refund Sync] markPermanentlyFailed() no afectó filas | key=${refund.idempotencyKey}")
                false
            }

            is SyncOutcome.Retryable -> {
                // ⚠️ `replay` sólo devuelve la clasificación; el detalle del fallo queda en su log.
                val affected = refundQueueRepository.release(
                    refund.idempotencyKey,
                    token,
                    retryCount = refund.retryCount + 1,
                    error = "error transitorio (intento ${refund.retryCount + 1})",
                )
                if (affected == 0) Timber.w("💸 [Refund Sync] release() no afectó filas | key=${refund.idempotencyKey}")
                false
            }
        }
    }
}
