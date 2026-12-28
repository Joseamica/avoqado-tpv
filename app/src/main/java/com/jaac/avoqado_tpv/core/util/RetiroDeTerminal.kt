package com.jaac.avoqado_tpv.core.util

import android.content.Context
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * hz:4c6cc82a:D12: Avoqado retiró esta terminal y hay que borrar su memoria. Lo guardado sin internet sube con la sucursal y la sesión que
 * [SecureStorage.clearAll] borra, así que primero sube y luego se borra. El SERVIDOR lo acepta aunque ya esté retirada (hz:4c6cc82a:D5).
 */
@Singleton
class RetiroDeTerminal @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureStorage: SecureStorage,
    private val databaseProvider: Provider<AvoqadoDatabase>,
) {
    /**
     * Borra la memoria y contesta true. Si queda algo que la sesión todavía puede subir, pide la subida, deja la terminal cerrada
     * ([SecureStorage.estaRetirada]) y contesta false: quien pregunta vuelve a llamar (la pantalla de activación, cada 10 s).
     */
    suspend fun borrarSiYaSubio(): Boolean {
        if (quedaPorSubir()) {
            secureStorage.marcarRetirada()
            PaymentSyncScheduler.runNow(context)
            LedgerSweepScheduler.runOnceNow(context) // las tarjetas aprobadas que faltan por registrar van por su propio camino
            Timber.w("🚨 [Retiro] Terminal retirada con dinero sin subir: se sube antes de borrar")
            return false
        }
        secureStorage.clearAll()
        return true
    }

    /** El aviso al abrir «Activar Terminal», antes de que el SERVIDOR conteste (o sin internet); null si no está retirada. */
    suspend fun avisoAlAbrir(): String? = if (secureStorage.estaRetirada()) aviso() else null

    /** Lo que lee quien tiene la terminal en la mano. */
    suspend fun aviso(): String {
        val cobros = leer(0) { syncIntentDao().contarCobrosPorSubir() + pendingPaymentDao().getPendingCount() + tarjetasSinResolver() }
        val cuantos = if (cobros == 1) "1 cobro" else "$cobros cobros"
        val subiendo = quedaPorSubir()
        return "Esta terminal fue retirada. " + when {
            subiendo && cobros > 0 -> "Está subiendo $cuantos: déjala prendida y con internet."
            subiendo -> "Está subiendo lo que tenía guardado: déjala prendida y con internet."
            cobros > 0 -> "Tiene $cuantos por subir: no la borres y avisa a Avoqado."
            else -> "Para volver a usarla, pide a Avoqado que la active."
        }
    }

    /** Las mismas tres cosas que pide [com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox] para subir, y algo en alguna cola. */
    private suspend fun quedaPorSubir(): Boolean {
        val venueId = secureStorage.getVenueId()
        if (venueId.isNullOrBlank() || secureStorage.getStaffId().isNullOrBlank() || secureStorage.getToken().isNullOrBlank()) return false
        return leer(false) {
            pendingPaymentDao().resetAllFailed() // las que agotaron sus intentos por la red también suben; las rechazadas, no
            syncIntentDao().hasPendingForVenue(venueId) || pendingPaymentDao().getPendingCount() > 0 ||
                pendingRefundDao().getPendingCount() > 0 || localShiftSessionDao().porReproducir(venueId).isNotEmpty() ||
                tarjetasSinResolver() > 0
        }
    }

    /** Cobros con tarjeta aprobados sin registrar o en duda, de los dos motores: los mismos que espera el borrado de fábrica (`CommandExecutor`). */
    private suspend fun AvoqadoDatabase.tarjetasSinResolver(): Int =
        paymentAttemptDao().countUnresolvedCharges() + withContext(Dispatchers.IO) { libretaDao().contarSinRegistrador() }

    /** Una base que no abre tampoco puede subir nada: se borra la memoria como siempre (la base no se toca). */
    private suspend fun <T> leer(siFalla: T, consulta: suspend AvoqadoDatabase.() -> T): T = try {
        databaseProvider.get().consulta()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "❌ [Retiro] No se pudo leer lo guardado")
        siFalla
    }
}
