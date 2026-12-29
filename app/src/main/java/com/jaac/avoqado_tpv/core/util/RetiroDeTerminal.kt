package com.jaac.avoqado_tpv.core.util

import android.content.Context
import androidx.room.withTransaction
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.cobropropio.DuenoDelLector
import com.jaac.avoqado_tpv.features.cobropropio.LectorDelProceso
import com.jaac.avoqado_tpv.features.giftcards.data.cobrosConSaldoSinConfirmar
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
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
     * La deja cerrada ([SecureStorage.estaRetirada]) y, si queda algo que la sesión todavía puede subir, pide la subida y contesta false.
     *
     * No borra nada: es lo que usa el latido de fondo, que corre también con la app abierta. Ahí puede haber dinero que todavía no está en
     * ninguna cola (el efectivo de Mesas mientras relee la cuenta, la devolución recién aprobada) y le falta la sesión.
     */
    suspend fun cerrar(): Boolean {
        secureStorage.marcarRetirada()
        // Si no se pudo leer, no se sabe: se conserva, como en el borrado de fábrica (`CommandExecutor`).
        if (!tieneConQueSubir() || !leer(true) { quedaPorSubir() }) return true
        leer(0) { pendingPaymentDao().resetAllFailed() } // las que agotaron sus intentos por la red también suben; las rechazadas, no
        PaymentSyncScheduler.runNow(context)
        LedgerSweepScheduler.runOnceNow(context) // las tarjetas aprobadas que faltan por registrar van por su propio camino
        Timber.w("🚨 [Retiro] Terminal retirada con dinero sin subir: se sube antes de borrar")
        return false
    }

    /**
     * Al abrir la app y en «Activar Terminal», donde ya nadie cobra: la cierra y, si ya no queda nada por subir, borra la memoria y contesta
     * true. Con false, quien pregunta vuelve a llamar (la pantalla de activación, cada 10 s).
     */
    suspend fun borrarSiYaSubio(): Boolean {
        if (!cerrar()) return false
        secureStorage.clearAll()
        secureStorage.marcarRetirada() // al volver a abrirla, también sin internet, dice que la retiraron y si le quedaron cobros
        return true
    }

    /**
     * hz:4c6cc82a:D18: nadie la retiró, pero el SERVIDOR la tiene activada en [venueId] y aquí recuerda otra ([DeviceInfoManager.activadaEnOtraSucursal]):
     * ningún PIN entraba. Contesta null si ya se puede pasar: quien llama vuelve a abrir la app, y ésa empieza en la nueva y sin nada de la
     * anterior ([SecureStorage.mudarAlReabrir]). Si todavía guarda algo sin registrar no se pasa, y contesta lo que lee
     * quien la tiene en la mano. No lo manda a subir, a diferencia de [cerrar]: con la terminal ya en otra sucursal, el SERVIDOR rechaza para
     * siempre el efectivo de Mesas que trae su turno.
     */
    suspend fun pasarA(venueId: String, nombre: String?): String? {
        avisoDeLaAnterior(nombre)?.let { return it }
        mudar(venueId)
        return null
    }

    /**
     * hz:ece191fe:D2: lo mismo que [pasarA], cuando quien la tiene en la mano metió el código de [venueId]. Es la salida de lo que nunca se va a
     * resolver aquí (hz:4c6cc82a:D18): con [aunqueGuardeAlgo] se pasa igual. Los cobros de la anterior no se borran: siguen guardados a su nombre.
     */
    suspend fun pasarConCodigo(venueId: String, nombre: String?, aunqueGuardeAlgo: Boolean): String? {
        if (!aunqueGuardeAlgo) avisoDeLaAnterior(nombre)?.let { return it }
        try {
            mudar(venueId)
        } catch (e: IllegalStateException) {
            Timber.e(e, "❌ [Retiro] No se puede borrar lo de la anterior: con el código se pasa sin borrarlo")
            secureStorage.saveVenueId(venueId)
        }
        return null
    }

    private fun mudar(venueId: String) {
        secureStorage.mudarAlReabrir(venueId)
        LectorDelProceso(context).anotarParaElSiguiente(DuenoDelLector.SDK) // como el borrado de fábrica: lo decide la configuración de la nueva
        Timber.w("🔄 [Retiro] Activada en otra sucursal: se pasa al volver a abrir la app")
    }

    /**
     * Qué guarda todavía de la sucursal que recuerda, ahora que el SERVIDOR la tiene en la de [nombre]; null si nada. Cuenta también lo que ya no
     * sube solo: el cobro o la devolución rechazados que nadie ha revisado, y la devolución aprobada o en duda que no entró a la cola. Sólo existen aquí.
     */
    suspend fun avisoDeLaAnterior(nombre: String?): String? {
        val (queda, cobros) = leer(true to 0) {
            val anterior = secureStorage.getVenueId().orEmpty()
            val sinRevisar = cobrosSinRevisar(anterior) + cobrosConSaldoSinConfirmar(secureStorage, anterior)
            val devoluciones = pendingRefundDao().blockingForVenue(anterior).size + paymentAttemptDao().contarDevolucionesSinCola(anterior)
            (sinRevisar + devoluciones > 0 || quedaPorSubir()) to cobrosPorSubir() + sinRevisar
        }
        if (!queda) return null
        Timber.w("⚠️ [Retiro] Activada en otra sucursal con algo de la anterior sin registrar: no se pasa")
        val cuanto = if (cobros > 0) enTexto(cobros) else "ventas, devoluciones o cortes"
        return "Esta terminal ahora es de ${nombre?.let { "«$it»" } ?: "otra sucursal"}. " +
            "Tiene $cuanto de la sucursal anterior sin registrar o sin revisar: no la borres y avisa a Avoqado."
    }

    fun estaRetirada(): Boolean = secureStorage.estaRetirada()

    /** El aviso al abrir «Activar Terminal», antes de que el SERVIDOR conteste (o sin internet); null si no está retirada. */
    suspend fun avisoAlAbrir(): String? = if (estaRetirada()) aviso() else null

    /** Lo que lee quien tiene la terminal en la mano. */
    suspend fun aviso(): String {
        // Las dos cosas en la misma foto: si el cobro entra entre una y otra, diría que hay dinero atorado. Si no se pudo leer, se cuida igual.
        var sinRevisar = 0
        var devoluciones = 0
        val (cobros, subiendo) = leer(0 to true) {
            // hz:ece191fe:D2: esto no sube solo. Se resuelve en su sucursal, y ya borrada la terminal no recuerda cuál era: cuentan todas.
            sinRevisar = cobrosSinRevisar(null) + cobrosConSaldoSinConfirmar(secureStorage)
            devoluciones = pendingRefundDao().run { getPendingCount() + getFailedCount() } + paymentAttemptDao().contarDevolucionesSinCola(null)
            cobrosPorSubir() to (tieneConQueSubir() && quedaPorSubir())
        }
        val cuantos = enTexto(cobros)
        return "Esta terminal fue retirada. " + when {
            // Lo que ya no puede subir solo (un cierre detrás de un cobro rechazado, la caja de otro negocio) se queda aquí: lo destraba Avoqado.
            subiendo && cobros > 0 -> "Está subiendo $cuantos: déjala prendida y con internet. $SI_NO_AVANZA"
            subiendo -> "Está subiendo lo que tenía guardado: déjala prendida y con internet. $SI_NO_AVANZA"
            sinRevisar > 0 -> "Tiene ${enTexto(cobros + sinRevisar)} sin registrar o sin revisar: no la borres y avisa a Avoqado."
            cobros > 0 -> "Tiene $cuantos por subir: no la borres y avisa a Avoqado."
            devoluciones > 0 -> "Tiene devoluciones sin registrar o sin revisar: no la borres y avisa a Avoqado."
            else -> "Para volver a usarla, pide a Avoqado que la active."
        }
    }

    /** Las mismas tres cosas que pide [com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox] para subir. */
    private fun tieneConQueSubir(): Boolean =
        listOf(secureStorage.getVenueId(), secureStorage.getStaffId(), secureStorage.getToken()).none { it.isNullOrBlank() }

    private suspend fun AvoqadoDatabase.cobrosPorSubir(): Int =
        syncIntentDao().contarCobrosPorSubir() + pendingPaymentDao().contarPorSubir() + tarjetasSinResolver()

    /** Cobros de [venueId] (null = de cualquiera) que el SERVIDOR rechazó para siempre, o registró por otro importe, y nadie ha descartado ni revisado. */
    private suspend fun AvoqadoDatabase.cobrosSinRevisar(venueId: String?): Int =
        syncIntentDao().contarCobrosRechazados(venueId) + pendingPaymentDao().contarSinRevisar(venueId)

    private fun enTexto(cobros: Int) = if (cobros == 1) "1 cobro" else "$cobros cobros"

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
