package com.jaac.avoqado_tpv.core.util

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.jaac.avoqado_tpv.core.data.workers.PaymentSyncWorker
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Payment Sync Scheduler
 *
 * Manages the lifecycle of the PaymentSyncWorker.
 * Follows Square Terminal and Toast POS patterns for offline payment queue management.
 *
 * **Responsibilities:**
 * - Start payment sync on login
 * - Stop payment sync on logout
 * - Configure sync interval and constraints
 * - Ensure only ONE payment sync worker runs at a time
 *
 * **Usage:**
 * ```kotlin
 * // Start payment sync (call on login success)
 * PaymentSyncScheduler.start(context)
 *
 * // Stop payment sync (call on logout)
 * PaymentSyncScheduler.stop(context)
 *
 * // Check if running
 * val isRunning = PaymentSyncScheduler.isRunning(context)
 * ```
 *
 * **Design Decisions:**
 * - **ExistingPeriodicWorkPolicy.KEEP**: Don't restart if already running
 * - **CONNECTED network constraint**: Only sync when network is available
 * - **15 minute interval**: Standard for POS offline queue (Square=15min, Toast=15min)
 * - **KEEP policy**: Avoid restarting sync on every login (preserves backoff state)
 *
 * **Why Static Object?**
 * - Payment sync scheduling doesn't hold state
 * - Simple API matching Android best practices (like NotificationManager)
 * - Avoids DI complexity for utility class
 *
 * **World-Class References:**
 * - Square Terminal: OfflineSyncScheduler with 15-min interval
 * - Toast POS: PaymentQueueScheduler with 15-min interval
 * - Stripe Terminal: TransactionSyncScheduler with exponential backoff
 */
object PaymentSyncScheduler {

    private const val PAYMENT_SYNC_WORK_NAME = "payment_sync_worker"
    private const val PAYMENT_SYNC_INTERVAL_MINUTES = 15L // Standard: Square=15min, Toast=15min

    /** Nombre único del worker inmediato. Sin esto, cada runNow() creaba uno nuevo. */
    const val IMMEDIATE_WORK_NAME = "payment_sync_now"

    /**
     * Start payment sync monitoring
     *
     * **When to call:**
     * - After successful login
     * - After app restart (if user already logged in)
     * - After first payment is queued
     *
     * **Behavior:**
     * - KEEPS existing worker if already running (KEEP policy)
     * - Starts after 15 minutes, then repeats every 15 minutes
     * - Runs in background even when app is closed
     *
     * **Constraints:**
     * - Requires network connection (CONNECTED)
     * - No battery/charging constraints (payments must sync ASAP)
     *
     * **Important:** Using KEEP policy prevents restarting worker on every login.
     * This preserves WorkManager's exponential backoff state if worker is retrying.
     *
     * @param context Application or Activity context
     */
    fun start(context: Context) {
        Timber.d("🚀 Starting payment sync scheduler (interval: ${PAYMENT_SYNC_INTERVAL_MINUTES}min)")

        // Define constraints: Only run when network is available
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED) // Don't run when offline
            .build()

        // Build periodic work request
        val paymentSyncWorkRequest = PeriodicWorkRequestBuilder<PaymentSyncWorker>(
            repeatInterval = PAYMENT_SYNC_INTERVAL_MINUTES,
            repeatIntervalTimeUnit = TimeUnit.MINUTES
        )
            .setConstraints(constraints)
            .addTag(PAYMENT_SYNC_WORK_NAME)
            .build()

        // Enqueue work (KEEP policy preserves existing worker)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PAYMENT_SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP, // Keep existing work if already running
            paymentSyncWorkRequest
        )

        // Arranque/reingreso: también puede haber sólo aperturas o cierres, sin pagos pendientes. Y revive las ventas FAILED pasajeras:
        // sin sesión, cada intento es un 401 y en ~33 min se quedaban detenidas hasta la siguiente reconexión (hz:1122f93f:D4).
        alVolverElServidor(context)
        Timber.d("✅ Payment sync scheduler started")
    }

    /** Marca de la pasada que pide la reconexión: revive las ventas FAILED transitorias antes de reclamar (encargo 29ef3d). */
    const val REVIVIR_FALLIDAS = "revivir_fallidas"

    /** Datos de entrada de la pasada de reconexión ([alVolverElServidor]). */
    fun datosDeReconexion(): androidx.work.Data = androidx.work.Data.Builder().putBoolean(REVIVIR_FALLIDAS, true).build()

    /**
     * Volvió el SERVIDOR tras un corte: una pasada que PRIMERO revive las ventas FAILED transitorias y luego sube todo
     * (encargo 29ef3d). APPEND, como [continuarDespuesDeEstaPasada]: si ya corre una pasada, ésta va detrás y no se pierde
     * (con el KEEP de [runNow] se perdía, y una venta revivida después de reclamar esperaba el periódico de 15 min).
     */
    fun alVolverElServidor(context: Context) {
        subidaSinRespuesta.set(false) // esta pasada ya la cubre (hz:1c2e2347:D6)
        val request = androidx.work.OneTimeWorkRequestBuilder<PaymentSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(datosDeReconexion())
            .addTag(PAYMENT_SYNC_WORK_NAME).build()
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK_NAME, androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /**
     * hz:1c2e2347:D6 (Codex r2 #1; founder 20-dic: «que los huecos sean extremadamente raros»): una apertura o un cierre de caja, o
     * el efectivo de Mesas que aparta el cierre, que falla SIN respuesta en un corte más corto de lo que tarda el aviso de conexión en
     * declararlo, esperaba la siguiente venta o el periódico de 15 min («Cierre pendiente» con el internet ya de vuelta). Se anota aquí,
     * en memoria, y la siguiente respuesta del SERVIDOR al aviso de conexión (cada 30 s) pide una pasada SÓLO DE CAJA: sube sola en
     * ~30 s, como Square (~1 min el cierre de caja hecho sin red, visto). La cola de VENTAS no entra: cada venta guarda en su fila cuándo
     * vuelve a subir, y el aviso pide su propia pasada cuando hay una que ya puede ([pedirPasadaDeVentas], hz:ee73fffa:D1).
     */
    private val subidaSinRespuesta = java.util.concurrent.atomic.AtomicBoolean(false)

    fun anotarSubidaSinRespuesta() = subidaSinRespuesta.set(true)

    /**
     * ¿La subida se cortó sin que el SERVIDOR contestara? Cualquier `IOException` (también «unexpected end of stream», Codex r4
     * #1); un 5xx (`BackendHttpException`) no, y la caja que espera su apertura tampoco (no es la red).
     */
    fun seCorto(error: Throwable?): Boolean =
        error is java.io.IOException && error !is com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException

    /** Se llama DESPUÉS de soltar la fila (Codex r4 #4): la pasada que pida el aviso ya la encuentra libre. */
    fun anotarSiSeCorto(error: Throwable?) {
        if (seCorto(error)) anotarSubidaSinRespuesta()
    }

    /** true (y la borra) si una subida falló sin respuesta desde la última vez. */
    internal fun tomarSubidaSinRespuesta(): Boolean = subidaSinRespuesta.getAndSet(false)

    /** Marca de la pasada sólo de caja: aperturas, efectivo de Mesas y cierres; nunca reclama ventas ni devoluciones. */
    const val SOLO_CAJA = "solo_caja"

    /**
     * Su propio nombre (Codex r8 #1): con el de la pasada inmediata, el KEEP de [runNow] se tragaba el pedido de una devolución o una
     * venta mientras corría la de caja, que no las sube.
     */
    const val CAJA_WORK_NAME = "payment_sync_solo_caja"

    /** El SERVIDOR contestó al aviso de conexión: si una caja quedó sin respuesta, UNA pasada sólo de caja detrás de la que corra. */
    fun alResponderElServidor(context: Context) {
        if (!tomarSubidaSinRespuesta()) return
        try {
            encolarPasadaDeCaja(context)
        } catch (e: Exception) {
            anotarSubidaSinRespuesta() // Codex r4 #6: si WorkManager no la guardó, el siguiente latido lo vuelve a pedir.
            throw e
        }
    }

    /** Pasada sólo de caja (APPEND detrás de la de caja que corra); también la que sigue cuando una avanzó y quedan cajas (Codex r8 #2). */
    fun encolarPasadaDeCaja(context: Context) {
        val request = androidx.work.OneTimeWorkRequestBuilder<PaymentSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(androidx.work.Data.Builder().putBoolean(SOLO_CAJA, true).build())
            .addTag(PAYMENT_SYNC_WORK_NAME).build()
        WorkManager.getInstance(context).enqueueUniqueWork(CAJA_WORK_NAME, androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Marca de la pasada sólo de ventas: las que ya pueden subir y el cierre que las espera; ni devoluciones, ni fotos, ni Mesas. */
    const val SOLO_VENTAS = "solo_ventas"

    /** Su propio nombre: una pasada normal ocupada con fotos (90 s cada una) o devoluciones no la retrasa. */
    const val VENTAS_WORK_NAME = "payment_sync_solo_ventas"

    /**
     * hz:ee73fffa:D1 · El SERVIDOR contestó al aviso de conexión y hay una venta que ya puede subir. KEEP basta: si ya corre una y ésta se
     * pierde, la siguiente respuesta (30 s) vuelve a preguntar. Puede ir a la par de una normal: cada venta se reclama por fila.
     */
    fun pedirPasadaDeVentas(context: Context) {
        val request = androidx.work.OneTimeWorkRequestBuilder<PaymentSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(androidx.work.Data.Builder().putBoolean(SOLO_VENTAS, true).build())
            .addTag(PAYMENT_SYNC_WORK_NAME).build()
        WorkManager.getInstance(context).enqueueUniqueWork(VENTAS_WORK_NAME, androidx.work.ExistingWorkPolicy.KEEP, request)
    }

    /** APPEND persiste la siguiente pasada aunque la inmediata actual aún esté RUNNING (KEEP la perdería). */
    fun continuarDespuesDeEstaPasada(context: Context) {
        val request = androidx.work.OneTimeWorkRequestBuilder<PaymentSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(PAYMENT_SYNC_WORK_NAME).build()
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK_NAME, androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /**
     * Stop payment sync monitoring
     *
     * **When to call:**
     * - On logout
     * - When terminal is deactivated
     *
     * **Behavior:**
     * - Cancels all pending and running payment sync workers
     * - Gracefully stops background execution
     *
     * **Important:** This does NOT delete queued payments from Room database.
     * Payments remain in queue and will sync when worker is restarted.
     *
     * @param context Application or Activity context
     */
    fun stop(context: Context) {
        Timber.d("🛑 Stopping payment sync scheduler")

        WorkManager.getInstance(context).cancelUniqueWork(PAYMENT_SYNC_WORK_NAME)

        Timber.d("✅ Payment sync scheduler stopped")
    }

    /**
     * Check if payment sync is currently running
     *
     * **Use cases:**
     * - Debugging: Verify sync started after login
     * - UI indicators: Show "Syncing..." badge on PaymentSuccessScreen
     * - Health checks: Ensure sync running in production
     *
     * @param context Application or Activity context
     * @return true if payment sync worker is enqueued or running
     */
    suspend fun isRunning(context: Context): Boolean {
        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(PAYMENT_SYNC_WORK_NAME)
            .get()

        val isRunning = workInfos.isNotEmpty() && workInfos.any { workInfo ->
            !workInfo.state.isFinished
        }

        Timber.d("Payment sync running: $isRunning")
        return isRunning
    }

    /**
     * Force immediate sync execution (for testing and manual retry)
     *
     * **Use cases:**
     * - Debugging: Test sync logic immediately
     * - User action: "Sync Now" button in UI
     * - After queueing payment: Trigger immediate sync attempt
     *
     * WorkManager doesn't guarantee immediate execution,
     * but this requests it to run ASAP (usually within 10 seconds).
     *
     * **Important:** This creates a ONE-TIME work request (doesn't affect periodic worker)
     *
     * @param context Application or Activity context
     */
    fun runNow(context: Context) {
        Timber.d("🔥 Requesting immediate payment sync execution")

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val immediateWorkRequest = androidx.work.OneTimeWorkRequestBuilder<PaymentSyncWorker>()
            .setConstraints(constraints)
            .build()

        // KEEP, no REPLACE: si ya hay un worker drenando la cola queremos que TERMINE.
        // REPLACE lo mataria a media tanda y las filas reclamadas tendrian que esperar
        // al umbral de stale-claim para volver a salir.
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            androidx.work.ExistingWorkPolicy.KEEP,
            immediateWorkRequest,
        )

        Timber.d("✅ Immediate payment sync requested")
    }

    /**
     * Get count of pending payments (for UI badge)
     *
     * **Use cases:**
     * - Show "3 payments pending" badge in app
     * - Display alert if failed payments > 0
     *
     * **Note:** This requires injecting PaymentQueueRepository.
     * For now, this is a placeholder for future implementation.
     *
     * Alternative: Use LiveData/Flow from repository in ViewModel layer.
     */
    // TODO: Implement getPendingCount() using repository (requires DI)
    // suspend fun getPendingCount(context: Context): Int { ... }
}
