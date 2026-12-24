package com.jaac.avoqado_tpv.features.tables.data.sync

import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.cuentaNacidaDe
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.noSeSeparo
import com.jaac.avoqado_tpv.features.tables.data.numero
import com.jaac.avoqado_tpv.features.tables.data.parsear
import com.jaac.avoqado_tpv.features.tables.data.texto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plan C, Task 5 — reconcilia [TableSession] con los acks que [SyncOutbox]
 * aplica al reproducir el outbox de Mesas. Puerto deliberado de
 * `avoqado-android/tables/data/TableSyncCoordinator.kt`, adaptado a que
 * `SyncOutbox` de este repo (Task 3) NO expone un `Flow<SyncAck>` — en vez de
 * eso, [replay] envuelve [SyncOutbox.replayNow] pasándole un callback: la
 * persistencia del ack (ACKED/REJECTED/RETRY, cuarentena) sigue siendo
 * responsabilidad EXCLUSIVA de [SyncOutbox.applyAck] (Task 3, ya verificado
 * en hardware); este coordinador NUNCA reimplementa esa lógica — solo
 * reacciona DESPUÉS de que ya se persistió, para:
 *
 * - Ack con el que nace una cuenta (OPEN_TABLE, o SPLIT_ORDER desde hz:14c40593:D5; ver [cuentaNacidaDe]):
 *   promover la sesión provisional (UUID local → id real del server).
 * - Ack de cualquier otro intent (`ACKED`, `result.orderId` == la sesión
 *   activa): refrescar la `version` (CAS) para que la siguiente ronda no
 *   choque con un 409 fantasma.
 * - `REJECTED`/`RETRY`: NUNCA mutan [TableSession] — la cuarentena visible ya
 *   la garantiza `SyncOutbox` (`rejectedIntents`/Task 9); este coordinador
 *   solo loguea, jamás descarta ni reintenta por su cuenta (ver
 *   `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.2: convertir
 *   un RETRY en REJECTED, o al revés, pierde el intent o rompe el FIFO).
 */
@Singleton
class TableSyncCoordinator @Inject constructor(
    private val outbox: SyncOutbox,
    private val tableSession: TableSession,
    private val pendingCart: PendingRoundCart,
) {

    /**
     * Reproduce el outbox de [venueId] ([SyncOutbox.replayNow]) y reconcilia
     * [TableSession] con cada ack, en el MISMO orden FIFO en que el server
     * los regresó. Hereda todas las garantías de [SyncOutbox.replayNow] sin
     * reimplementarlas: batch cortado en el primer `RETRY`, sin lanzar ante
     * fallo de red/HTTP, `CancellationException` intacta.
     */
    suspend fun replay(venueId: String) {
        outbox.replayNow(venueId) { intent, ack -> handleAck(intent, ack) }
    }

    /** Recuperación productiva: el mismo callback, con el presupuesto de un lote del outbox. */
    suspend fun replayCurrentVenueBatch(): SyncOutbox.ReplayProgress =
        outbox.replayCurrentVenueBatch { intent, ack -> handleAck(intent, ack) }

    // El worker llega desde Default. Carrito, sesión y versión comparten el dueño de UI;
    // el ACK ya es durable y dentro de esta unidad no hay I/O ni suspensión entre guardas/escrituras.
    private suspend fun handleAck(intent: SyncIntentEntity, ack: SyncIntentAck) = withContext(Dispatchers.Main.immediate) {
        when {
            ack.isAcked -> handleAcked(intent, ack)

            ack.isRejected -> Timber.w(
                "🚫 [TableSync] %s %s rechazado (%s): %s — cuarentena visible, sesión intacta",
                intent.type,
                intent.id,
                ack.errorCode,
                ack.message,
            )

            ack.isRetry -> Timber.d(
                "🔁 [TableSync] %s %s en RETRY (%s) — sigue PENDING, sesión intacta",
                intent.type,
                intent.id,
                ack.errorCode,
            )

            else -> Unit
        }
    }

    private fun handleAcked(intent: SyncIntentEntity, ack: SyncIntentAck) {
        val result = ack.result ?: return
        cuentaNacidaDe(intent.type, parsear(intent.payloadJson)?.asJsonObject, result)?.let { (local, cuenta) ->
            onAck(intent.type, local, cuenta.orderId, cuenta.orderNumber, cuenta.version)
        }
        // Al separar, `orderId` es la original y su versión nueva viene en `sourceVersion`.
        onAck(intent.type, localOrderId = null, result.texto("orderId"), version = (result.numero("sourceVersion") ?: result.numero("version"))?.toInt())
    }

    /**
     * hz:14c40593:D5 (r2·6): si la separación que iba a crear la cuenta [nueva] no procedió ([noSeSeparo]), esa cuenta no existe: lo
     * capturado en ella y sin enviar pasa a la original, igual que el SERVIDOR hace con sus rondas, y la sesión también. Se lee de la
     * cola, así que da igual quién recibió el rechazo; repetirla no hace nada.
     *
     * @return la separación que no se hizo, o `null` si sigue en la cola, ya entró o no hay ninguna.
     */
    suspend fun regresarSiNoSeSeparo(venueId: String, nueva: String): SeparacionQueNoSeHizo? {
        val noSeHizo = outbox.separacionesQueMencionan(venueId, nueva)
            .filter { it.noSeSeparo }
            .firstNotNullOfOrNull { fila ->
                parsear(fila.payloadJson)?.asJsonObject?.takeIf { it.texto("newLocalOrderId") == nueva }?.texto("orderId")
                    ?.let {
                        SeparacionQueNoSeHizo(
                            it, porResolver = fila.status == SyncIntentEntity.STATUS_REJECTED, motivo = fila.message,
                            conCobro = outbox.hayCobroQueMenciona(venueId, nueva),
                        )
                    }
            }
            ?: return null
        withContext(Dispatchers.Main.immediate) {
            // El carrito antes que la sesión, como en [onAck].
            pendingCart.promote(nueva, noSeHizo.original)
            tableSession.regresarALaOriginal(nueva, noSeHizo.original)
        }
        return noSeHizo
    }

    /** [original] = la cuenta donde siguen los productos. [porResolver] = está en «Acciones rechazadas». [motivo] = el texto del SERVIDOR. [conCobro] = en
     *  la nueva se cobró en efectivo: el SERVIDOR pone ese dinero en la [original]. */
    data class SeparacionQueNoSeHizo(val original: String, val porResolver: Boolean, val motivo: String?, val conCobro: Boolean)

    /**
     * Reconciliación pública — testeable sin levantar Room/Retrofit (ver
     * `TableSyncCoordinatorTest`). Es el único punto que muta [TableSession]
     * en reacción a un ack:
     *
     * - `localOrderId` + `serverOrderId` presentes (OPEN_TABLE o SPLIT_ORDER
     *   ACKED): [TableSession.promoteProvisional]. `intentType` se exige a
     *   propósito — defensa extra para que ningún otro tipo de intent (que
     *   por accidente trajera ambos campos en su `result`) dispare una
     *   promoción que no le corresponde.
     * - Solo `serverOrderId`, y coincide con la sesión activa: refresca la
     *   `version`. Una orden distinta (otra mesa, otro dispositivo) nunca
     *   toca la sesión activa.
     */
    fun onAck(
        intentType: String,
        localOrderId: String?,
        serverOrderId: String?,
        orderNumber: String? = null,
        version: Int? = null,
    ) {
        when {
            (intentType == SyncIntentTypes.OPEN_TABLE || intentType == SyncIntentTypes.SPLIT_ORDER) &&
                localOrderId != null && serverOrderId != null -> {
                // Antes que la sesión: quien ya vea el id real encuentra el carrito sin enviar de esa misma cuenta.
                pendingCart.promote(localOrderId, serverOrderId)
                tableSession.promoteProvisional(localOrderId, serverOrderId, orderNumber, version ?: 1)
            }

            serverOrderId != null && tableSession.current()?.orderId == serverOrderId ->
                version?.let { tableSession.updateVersion(it) }
        }
    }
}
