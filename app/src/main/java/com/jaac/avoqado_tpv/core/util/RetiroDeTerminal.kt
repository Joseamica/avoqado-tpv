package com.jaac.avoqado_tpv.core.util

import android.content.Context
import androidx.room.withTransaction
import com.avoqado.cobropropio.dominio.Operacion
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.cobropropio.DuenoDelLector
import com.jaac.avoqado_tpv.features.cobropropio.LectorDelProceso
import com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorSubir
import com.jaac.avoqado_tpv.features.giftcards.data.cobrosConSaldoSinConfirmar
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandInbox
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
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
    private val commandInbox: CommandInbox,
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
        return yaSubio()
    }

    /** true si ya no queda nada que la sesión de su sucursal pueda subir. Si queda, pide la subida. También lo espera el borrado de fábrica. */
    suspend fun yaSubio(): Boolean {
        if (!tieneConQueSubir()) return true
        val guarda = leer {
            pendingPaymentDao().resetAllFailed() // las que agotaron sus intentos por la red también suben; las rechazadas, no
            loDeSuSucursal()
        }
        if (guarda.porSubir == 0) return true
        PaymentSyncScheduler.runNow(context)
        LedgerSweepScheduler.runOnceNow(context) // las tarjetas aprobadas que faltan por registrar van por su propio camino
        Timber.w("🚨 [Retiro] Retirada o en otra sucursal con algo sin subir: primero sube")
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
        if (leer { loDeSuSucursal() }.total > 0) {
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
     * anterior ([SecureStorage.mudarAlReabrir]). Si todavía guarda algo sin registrar no se pasa: lo pide subir con la sesión de su sucursal, que el
     * SERVIDOR acepta aunque la terminal ya sea de otra (hz:f41aa8e2:D1), y contesta lo que lee quien la tiene en la mano.
     */
    suspend fun pasarA(venueId: String, nombre: String?): String? {
        avisoDeLaAnterior(nombre)?.let { yaSubio(); return it }
        check(!secureStorage.mudanzaFallida) { "Could not clear the previous venue" }
        mudar(venueId)
        return null
    }

    /**
     * hz:ece191fe:D2: lo mismo que [pasarA], cuando quien la tiene en la mano metió el código de [venueId]. Es la salida de lo que nunca se va a
     * resolver aquí (hz:4c6cc82a:D18): con [aunqueGuardeAlgo] se pasa igual. Los cobros de la anterior no se borran: siguen guardados a su nombre.
     */
    suspend fun pasarConCodigo(venueId: String, nombre: String?, aunqueGuardeAlgo: Boolean): String? {
        if (!aunqueGuardeAlgo) avisoDeLaAnterior(nombre)?.let { yaSubio(); return it }
        mudar(venueId)
        return null
    }

    private fun mudar(venueId: String) {
        commandInbox.cumplirTraslado(venueId) // antes: si la app muere entre los dos, se pasa al abrir y el recibo ya está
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
        val conSesion = tieneConQueSubir()
        var todoSube = false
        val guarda = leer { loDeSuSucursal().also { todoSube = conSesion && it.total == it.porSubir } }
        if (guarda.total == 0) return null
        Timber.w("⚠️ [Retiro] Activada en otra sucursal con algo de la anterior sin registrar: no se pasa")
        return "Esta terminal ahora es de ${nombre?.let { "«$it»" } ?: "otra sucursal"}. " +
            "Tiene ${guarda.enTexto()} de la sucursal anterior ${queHacer(todoSube)}"
    }

    fun estaRetirada(): Boolean = secureStorage.estaRetirada()

    /** El aviso de «Activar Terminal» antes de que el SERVIDOR conteste, o sin internet. */
    suspend fun avisoAlAbrir(): String? = if (estaRetirada()) aviso() else avisoSiGuarda()

    /** Lo que lee quien tiene la terminal en la mano. Cuenta lo de todas las sucursales: aquí ya nadie puede entrar a revisarlo. */
    suspend fun aviso(): String =
        "Esta terminal fue retirada. " + (loQueGuarda()?.let { "Tiene $it" } ?: "Para volver a usarla, pide a Avoqado que la active.")

    /** Mientras se ve «Activar Terminal» alguien puede borrarla: dice lo que guarda, haya contestado lo que haya contestado el SERVIDOR. null si nada. */
    suspend fun avisoSiGuarda(): String? = loQueGuarda()?.let { "Esta terminal tiene $it" }

    private suspend fun loQueGuarda(): String? {
        val conSesion = tieneConQueSubir()
        // Lo que no puede subir solo (lo rechazado y el cierre que lo espera, lo de otra sucursal, lo que no se dejó leer) lo destraba Avoqado:
        // esperar no sirve.
        var todoSube = false
        val guarda = leer { loGuardado(null).also { todoSube = conSesion && it.total == loDeSuSucursal().porSubir } }
        if (guarda.total == 0) return null
        return "${guarda.enTexto()} ${queHacer(todoSube)}"
    }

    private fun queHacer(todoSube: Boolean): String =
        "sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado" + if (todoSube) " si en una hora dice lo mismo." else "."

    /** Las mismas tres cosas que pide [com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox] para subir. */
    private fun tieneConQueSubir(): Boolean =
        listOf(secureStorage.getVenueId(), secureStorage.getStaffId(), secureStorage.getToken()).none { it.isNullOrBlank() }

    /**
     * Lo que sólo existe en esta terminal, por tipo y completo: una lista que calla algo deja olvidado justo eso. [porSubir] es cuánto de ello sube solo
     * con la sesión de su sucursal; lo demás lo rechazó el SERVIDOR, lo registró distinto o no se sabe si pasó, y lo resuelve ahí una persona.
     */
    private class Guardado(val cobros: Int, val devoluciones: Int, val cuentas: Int, val cajas: Int, val otros: Int, val porSubir: Int) {
        val total = cobros + devoluciones + cuentas + cajas + otros

        fun enTexto(): String {
            val lista = listOfNotNull(
                (if (cobros == 1) "1 cobro" else "$cobros cobros").takeIf { cobros > 0 },
                (if (devoluciones == 1) "1 devolución" else "$devoluciones devoluciones").takeIf { devoluciones > 0 },
                (if (cuentas == 1) "1 cuenta de «Pagar después»" else "$cuentas cuentas de «Pagar después»").takeIf { cuentas > 0 },
                "aperturas o cierres de caja".takeIf { cajas > 0 }, // sin número: abrir y cerrar sin internet son dos, en una sola fila
                (if (total == otros) "movimientos" else "otros movimientos").takeIf { otros > 0 },
            )
            return if (lista.size == 1) lista.single() else lista.dropLast(1).joinToString(", ") + " y " + lista.last()
        }
    }

    /**
     * hz:ece191fe:D2: la única cuenta de lo que guarda [venueId] (null = todas), para las tres preguntas: si se puede borrar, si se puede pasar a otra
     * sucursal y qué se lee.
     */
    private suspend fun AvoqadoDatabase.loGuardado(venueId: String?): Guardado {
        // Los cobros con tarjeta, de los dos motores, son los mismos que espera el borrado de fábrica (`CommandExecutor`).
        val cobros = syncIntentDao().contarCobrosPorSubir(venueId) + pendingPaymentDao().contarPorSubir(venueId) +
            paymentAttemptDao().countUnresolvedCharges(venueId) + libretaDao().contarSinRegistrador(venueId, Operacion.VENTA)
        val devoluciones = pendingRefundDao().getPendingCount(venueId) + libretaDao().contarSinRegistrador(venueId, Operacion.CANCELACION)
        val cajas = localShiftSessionDao().contarPorReproducir(venueId)
        val otros = syncIntentDao().contarLoDemas(venueId, SyncIntentEntity.STATUS_PENDING) + libretaDao().contarSinRecibo(venueId)
        return Guardado(
            cobros = cobros + syncIntentDao().contarCobrosRechazados(venueId) + pendingPaymentDao().contarSinRevisar(venueId) +
                paymentAttemptDao().contarPorReconocer(venueId) + cobrosConSaldoSinConfirmar(secureStorage, venueId),
            devoluciones = devoluciones + pendingRefundDao().getFailedCount(venueId) + paymentAttemptDao().contarDevolucionesSinCola(venueId),
            cuentas = CuentasPorSubir.sinRegistrar(context, venueId), // hz:ec8ddb18:D3: viven fuera de la base, y el borrado no se las lleva
            cajas = cajas + localShiftSessionDao().contarSinRevisar(venueId),
            otros = otros + syncIntentDao().contarLoDemas(venueId, SyncIntentEntity.STATUS_REJECTED),
            porSubir = cobros + devoluciones + CuentasPorSubir.porSubir(context, venueId) + cajas + otros,
        )
    }

    /** Lo único que su sesión puede subir: la venta de un turno, el corte o la mesa de otra sucursal, no. */
    private suspend fun AvoqadoDatabase.loDeSuSucursal(): Guardado = loGuardado(secureStorage.getVenueId().orEmpty())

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
        val NO_SE_SABE = Guardado(cobros = 0, devoluciones = 0, cuentas = 0, cajas = 0, otros = 1, porSubir = 1)
    }
}
