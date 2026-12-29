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
        if (!tieneConQueSubir()) return true
        val sube = leer {
            pendingPaymentDao().resetAllFailed() // las que agotaron sus intentos por la red también suben; las rechazadas, no
            loQueSubeConEstaSesion()
        }
        if (sube.porSubir == 0) return true
        PaymentSyncScheduler.runNow(context)
        LedgerSweepScheduler.runOnceNow(context) // las tarjetas aprobadas que faltan por registrar van por su propio camino
        Timber.w("🚨 [Retiro] Terminal retirada con dinero sin subir: se sube antes de borrar")
        return false
    }

    /**
     * Al abrir la app y en «Activar Terminal», donde ya nadie cobra: la cierra y, si ya no guarda nada de su sucursal, borra la memoria y contesta
     * true. Con false, quien pregunta vuelve a llamar (la pantalla de activación, cada 10 s).
     *
     * Si guarda algo que ya no va a subir solo (founder, 29-dic, hz:ece191fe:D2): sólo sale quien estaba adentro. Sigue siendo de su sucursal, la única
     * donde se resuelve: si la reactivan ahí, sigue con lo suyo; si es en otra, antes lo dice ([pasarA]).
     */
    suspend fun borrarSiYaSubio(): Boolean {
        if (!cerrar()) return false
        if (leer { loGuardado(secureStorage.getVenueId().orEmpty()) }.hay) {
            secureStorage.clearSession()
            return false
        }
        secureStorage.clearAll()
        secureStorage.marcarRetirada() // al volver a abrirla, también sin internet, dice que la retiraron y si le queda algo de otra sucursal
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
            val anterior = secureStorage.getVenueId()
            val retirada = secureStorage.estaRetirada()
            // Lo que no puede pasar a la nueva: quién estaba adentro y cómo cobraba. Quitarlo no necesita leerlo, y queda en disco junto con la nueva.
            secureStorage.clearSession()
            secureStorage.clearTpvSettings()
            if (!secureStorage.saveVenueId(venueId)) {
                anterior?.let(secureStorage::saveVenueId) // el intento fallido ya dejó la nueva en memoria: la siguiente pregunta la daría por pasada
                if (retirada) secureStorage.marcarRetirada()
                throw e
            }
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
     * sube solo: el cobro, la devolución o el corte rechazados que nadie ha revisado, y la devolución aprobada o en duda que no entró a la cola. Sólo
     * existen aquí. Lo de otras sucursales no cuenta: ya se avisó al dejarlas, y detendría a la que vuelve justo a resolverlo (hz:ece191fe:D2).
     */
    suspend fun avisoDeLaAnterior(nombre: String?): String? {
        val guarda = leer { loGuardado(secureStorage.getVenueId().orEmpty()) }
        if (!guarda.hay) return null
        Timber.w("⚠️ [Retiro] Activada en otra sucursal con algo de la anterior sin registrar: no se pasa")
        return "Esta terminal ahora es de ${nombre?.let { "«$it»" } ?: "otra sucursal"}. " +
            "Tiene ${guarda.enTexto()} de la sucursal anterior sin registrar o sin revisar: no la borres y avisa a Avoqado."
    }

    fun estaRetirada(): Boolean = secureStorage.estaRetirada()

    /** El aviso al abrir «Activar Terminal», antes de que el SERVIDOR conteste (o sin internet); null si no está retirada. */
    suspend fun avisoAlAbrir(): String? = if (estaRetirada()) aviso() else null

    /** Lo que lee quien tiene la terminal en la mano. Cuenta lo de todas las sucursales: aquí ya nadie puede entrar a revisarlo. */
    suspend fun aviso(): String {
        // Las dos cosas en la misma foto: si el cobro entra entre una y otra, diría que hay dinero atorado.
        var sube = NO_SE_SABE
        val todo = leer { loGuardado(null).also { sube = loQueSubeConEstaSesion() } }
        val subiendo = tieneConQueSubir() && sube.porSubir > 0
        val queda = if (subiendo) todo.sinLoQueSube(sube) else todo
        return "Esta terminal fue retirada. " + when {
            // Lo que ya no puede subir solo (un cierre detrás de un cobro rechazado, la caja de otro negocio) se queda aquí: lo destraba Avoqado.
            subiendo -> "Está subiendo ${if (sube.cobrosPorSubir > 0) enCobros(sube.cobrosPorSubir) else "lo que tenía guardado"}: déjala prendida y con internet. " +
                if (queda.hay) "También tiene ${queda.enTexto()} $SIN_REVISAR" else "Si en una hora dice lo mismo, avisa a Avoqado."
            queda.sinRevisar > 0 -> "Tiene ${queda.enTexto()} $SIN_REVISAR"
            queda.hay -> "Tiene ${if (queda.cobrosPorSubir > 0) enCobros(queda.cobrosPorSubir) else "algo"} por subir: no la borres y avisa a Avoqado."
            else -> "Para volver a usarla, pide a Avoqado que la active."
        }
    }

    /** Las mismas tres cosas que pide [com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox] para subir. */
    private fun tieneConQueSubir(): Boolean =
        listOf(secureStorage.getVenueId(), secureStorage.getStaffId(), secureStorage.getToken()).none { it.isNullOrBlank() }

    /**
     * Lo que sólo existe en esta terminal. «Por subir» sube solo si hay con qué; «sin revisar», no: el SERVIDOR lo rechazó o lo registró distinto, o no
     * se sabe si pasó, y lo resuelve una persona en su sucursal. «Otros» son devoluciones y cortes; «resto», rondas de Mesas y recibos.
     */
    private data class Guardado(val cobrosPorSubir: Int, val otrosPorSubir: Int, val restoPorSubir: Int, val cobrosSinRevisar: Int, val otrosSinRevisar: Int) {
        val porSubir = cobrosPorSubir + otrosPorSubir + restoPorSubir
        val sinRevisar = cobrosSinRevisar + otrosSinRevisar
        val hay = porSubir + sinRevisar > 0

        fun sinLoQueSube(sube: Guardado) = copy(
            cobrosPorSubir = cobrosPorSubir - sube.cobrosPorSubir, otrosPorSubir = otrosPorSubir - sube.otrosPorSubir, restoPorSubir = restoPorSubir - sube.restoPorSubir,
        )

        fun enTexto(): String {
            val cobros = cobrosPorSubir + cobrosSinRevisar
            return when {
                cobros == 0 -> "ventas, devoluciones o cortes"
                otrosPorSubir + otrosSinRevisar > 0 -> "${enCobros(cobros)} y devoluciones o cortes"
                else -> enCobros(cobros)
            }
        }
    }

    /**
     * hz:ece191fe:D2: la única cuenta de lo que guarda, para las tres preguntas: si se puede borrar, si se puede pasar a otra sucursal y qué se lee.
     * [venueId] null = de todas. [ventasDe]: de quién contar las ventas y devoluciones de la cola.
     */
    private suspend fun AvoqadoDatabase.loGuardado(venueId: String?, ventasDe: String? = venueId): Guardado = Guardado(
        // Los cobros con tarjeta, de los dos motores, son los mismos que espera el borrado de fábrica (`CommandExecutor`).
        cobrosPorSubir = syncIntentDao().contarCobrosPorSubir(venueId) + pendingPaymentDao().contarPorSubir(ventasDe) +
            paymentAttemptDao().countUnresolvedCharges(venueId) + libretaDao().contarSinRegistrador(venueId),
        otrosPorSubir = pendingRefundDao().getPendingCount(ventasDe) + localShiftSessionDao().contarPorReproducir(venueId),
        restoPorSubir = syncIntentDao().contarLoDemasPorSubir(venueId) +
            libretaDao().candidatosAlRegistro(venueId ?: secureStorage.getVenueId().orEmpty(), Long.MAX_VALUE).size,
        cobrosSinRevisar = syncIntentDao().contarCobrosRechazados(venueId) + pendingPaymentDao().contarSinRevisar(venueId) +
            paymentAttemptDao().contarPorReconocer(venueId) + cobrosConSaldoSinConfirmar(secureStorage, venueId),
        otrosSinRevisar = pendingRefundDao().getFailedCount(venueId) + paymentAttemptDao().contarDevolucionesSinCola(venueId) +
            localShiftSessionDao().contarSinRevisar(venueId),
    )

    /** Mesas, los cortes y las tarjetas sólo suben con la sesión de su sucursal; las ventas y devoluciones de la cola las manda la que haya. */
    private suspend fun AvoqadoDatabase.loQueSubeConEstaSesion(): Guardado = loGuardado(secureStorage.getVenueId().orEmpty(), ventasDe = null)

    /** En una sola foto: entre dos lecturas, un cobro que pasa de una cola a otra no estaría en ninguna. Si no se puede leer, no se sabe: se cuida igual. */
    private suspend fun leer(consulta: suspend AvoqadoDatabase.() -> Guardado): Guardado = try {
        val db = databaseProvider.get()
        db.withTransaction { db.consulta() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "❌ [Retiro] No se pudo leer lo guardado")
        NO_SE_SABE
    }

    private companion object {
        const val SIN_REVISAR = "sin registrar o sin revisar: no la borres y avisa a Avoqado."
        val NO_SE_SABE = Guardado(cobrosPorSubir = 0, otrosPorSubir = 0, restoPorSubir = 1, cobrosSinRevisar = 0, otrosSinRevisar = 0)

        fun enCobros(n: Int) = if (n == 1) "1 cobro" else "$n cobros"
    }
}
