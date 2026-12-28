package com.jaac.avoqado_tpv.core.util

import android.content.Context
import androidx.room.withTransaction
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutionWindow
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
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
     *
     * Con una pantalla de trabajo abierta sólo la marca: puede traer dinero que todavía no está en ninguna cola (el efectivo de Mesas mientras
     * relee la cuenta, la devolución que AngelPay acaba de aprobar). `SalidaPorRetiro` la lleva a «Activar Terminal» y ahí se borra.
     */
    suspend fun borrarSiYaSubio(): Boolean {
        if (CommandExecutionWindow.enPantallaDeTrabajo()) {
            secureStorage.marcarRetirada()
            return false
        }
        // Si no se pudo leer, no se sabe: se conserva, como en el borrado de fábrica (`CommandExecutor`).
        if (tieneConQueSubir() && leer(true) { quedaPorSubir() }) {
            secureStorage.marcarRetirada()
            leer(0) { pendingPaymentDao().resetAllFailed() } // las que agotaron sus intentos por la red también suben; las rechazadas, no
            PaymentSyncScheduler.runNow(context)
            LedgerSweepScheduler.runOnceNow(context) // las tarjetas aprobadas que faltan por registrar van por su propio camino
            Timber.w("🚨 [Retiro] Terminal retirada con dinero sin subir: se sube antes de borrar")
            return false
        }
        secureStorage.clearAll()
        secureStorage.marcarRetirada() // al volver a abrirla, también sin internet, dice que la retiraron y si le quedaron cobros
        return true
    }

    fun estaRetirada(): Boolean = secureStorage.estaRetirada()

    /** El aviso al abrir «Activar Terminal», antes de que el SERVIDOR conteste (o sin internet); null si no está retirada. */
    suspend fun avisoAlAbrir(): String? = if (estaRetirada()) aviso() else null

    /** Lo que lee quien tiene la terminal en la mano. */
    suspend fun aviso(): String {
        // Las dos cosas en la misma foto: si el cobro entra entre una y otra, diría que hay dinero atorado. Si no se pudo leer, se cuida igual.
        val (cobros, subiendo) = leer(0 to true) {
            syncIntentDao().contarCobrosPorSubir() + pendingPaymentDao().contarPorSubir() + tarjetasSinResolver() to
                (tieneConQueSubir() && quedaPorSubir())
        }
        val cuantos = if (cobros == 1) "1 cobro" else "$cobros cobros"
        return "Esta terminal fue retirada. " + when {
            // Lo que ya no puede subir solo (un cierre detrás de un cobro rechazado, la caja de otro negocio) se queda aquí: lo destraba Avoqado.
            subiendo && cobros > 0 -> "Está subiendo $cuantos: déjala prendida y con internet. $SI_NO_AVANZA"
            subiendo -> "Está subiendo lo que tenía guardado: déjala prendida y con internet. $SI_NO_AVANZA"
            cobros > 0 -> "Tiene $cuantos por subir: no la borres y avisa a Avoqado."
            else -> "Para volver a usarla, pide a Avoqado que la active."
        }
    }

    /** Las mismas tres cosas que pide [com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox] para subir. */
    private fun tieneConQueSubir(): Boolean =
        listOf(secureStorage.getVenueId(), secureStorage.getStaffId(), secureStorage.getToken()).none { it.isNullOrBlank() }

    /** Algo en alguna cola. */
    private suspend fun AvoqadoDatabase.quedaPorSubir(): Boolean {
        val venueId = secureStorage.getVenueId().orEmpty()
        return syncIntentDao().hasPendingForVenue(venueId) || pendingPaymentDao().contarPorSubir() > 0 ||
            pendingRefundDao().getPendingCount() > 0 || localShiftSessionDao().porReproducir(venueId).isNotEmpty() ||
            tarjetasSinResolver() > 0 || libretaDao().candidatosAlRegistro(venueId, Long.MAX_VALUE).isNotEmpty()
    }

    /** Cobros con tarjeta aprobados sin registrar o en duda, de los dos motores: los mismos que espera el borrado de fábrica (`CommandExecutor`). */
    private suspend fun AvoqadoDatabase.tarjetasSinResolver(): Int =
        paymentAttemptDao().countUnresolvedCharges() + libretaDao().contarSinRegistrador()

    /** En una sola foto: entre dos lecturas, un cobro que pasa de una cola a otra no estaría en ninguna. */
    private suspend fun <T> leer(siFalla: T, consulta: suspend AvoqadoDatabase.() -> T): T = try {
        val db = databaseProvider.get()
        db.withTransaction { db.consulta() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "❌ [Retiro] No se pudo leer lo guardado")
        siFalla
    }

    private companion object {
        const val SI_NO_AVANZA = "Si en una hora dice lo mismo, avisa a Avoqado."
    }
}
