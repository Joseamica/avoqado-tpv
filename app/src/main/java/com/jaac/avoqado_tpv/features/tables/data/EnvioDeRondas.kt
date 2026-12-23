package com.jaac.avoqado_tpv.features.tables.data

import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * hz:403fe421:D6 (founder, 16-dic): «Enviar ronda» lo termina la app, no la pantalla. Antes salir al plano cortaba el envío y había que
 * adivinar si la ronda quedó en la cola, si la rechazaron y dónde debía verse: cinco revisiones seguidas encontraron huecos de ahí.
 *
 * La sucursal, la cuenta, la versión y la llave se fijan al tocar el botón. Lo que va en camino está apartado en [PendingRoundCart], con su
 * cuenta: no se puede mandar otra vez ni cobrar la mesa sin ello, aunque se salga y se vuelva a entrar.
 */
@Singleton
class EnvioDeRondas @Inject constructor(
    private val pendingCart: PendingRoundCart,
    private val tableSession: TableSession,
    private val repository: TablesRepository,
    private val syncOutbox: SyncOutbox,
    private val saldoDeMesaSinRed: SaldoDeMesaSinRed,
) {
    sealed interface Desenlace {
        /** Está en la cuenta. */
        data object Enviada : Desenlace

        /** Está en la cola de la terminal y se manda sola. */
        data object Encolada : Desenlace

        /** Volvió a «Por enviar» de su cuenta. */
        data class Devuelta(val error: Throwable) : Desenlace

        /** El SERVIDOR no la aceptó y el mesero ya no está en la cuenta: queda en «Acciones rechazadas». */
        data object Rechazada : Desenlace
    }

    data class Termino(val cuenta: String, val desenlace: Desenlace)

    // Main: decidir si la cuenta sigue a la vista y mover sus productos es un solo paso, sin que un «atrás» se meta en medio.
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _terminos = MutableSharedFlow<Termino>(extraBufferCapacity = 16)

    /** Cómo acabó cada ronda, para la pantalla que esté viendo esa cuenta. Si ninguna la ve, no hace falta avisar a nadie más. */
    val terminos: SharedFlow<Termino> = _terminos.asSharedFlow()

    /** Manda todo lo capturado de [sesion]. `false` si no había nada o ya va una ronda suya en camino. */
    fun enviar(venueId: String, sesion: TableSession.Active): Boolean {
        val ronda = pendingCart.apartar(sesion.orderId) ?: return false
        val intentId = UUID.randomUUID().toString()
        alcance.launch {
            val desenlace = try {
                if (sesion.isProvisional) encolar(venueId, sesion, ronda, intentId) else mandar(venueId, sesion, ronda, intentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Sólo lo que falla antes de guardarla la devuelve ([RondaNoGuardadaException]); después, la cola ya la tiene.
                Timber.e(e, "❌ [Tables] El envío de la ronda terminó con un error inesperado")
                pendingCart.terminar(ronda, enLaColaComo = intentId)
                Desenlace.Encolada
            }
            _terminos.tryEmit(Termino(ronda.cuenta, desenlace))
        }
        return true
    }

    /** La cuenta todavía no existe en el SERVIDOR (se abrió sin red): la ronda sólo puede ir por la cola. */
    private suspend fun encolar(
        venueId: String,
        sesion: TableSession.Active,
        ronda: PendingRoundCart.RondaEnCamino,
        intentId: String,
    ): Desenlace {
        val payload = tableSession.buildAddItemsPayload(ronda.items, sesion)
        payload.addProperty(SyncOutbox.DESCRIPCION_LOCAL, describir(sesion, ronda))
        val enCola = try {
            syncOutbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, payload, intentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return devolver(ronda, RondaNoGuardadaException(e))
        }
        anotarValor(ronda, enCola)
        pendingCart.terminar(ronda, enLaColaComo = enCola)
        return Desenlace.Encolada
    }

    /**
     * D86: la cola no trae precios; el valor de la ronda al mandarla se anota aparte, por id del intent, para que «Pagar» sepa cuánto cobrar en
     * una mesa abierta sin red (ver SaldoDeMesaSinRed) y, desde hz:14c40593:D5, en una cuenta del SERVIDOR que se separó sin red.
     */
    private fun anotarValor(ronda: PendingRoundCart.RondaEnCamino, intentId: String) = saldoDeMesaSinRed.libreta.anotarRonda(
        ronda.cuenta,
        intentId,
        ronda.lineas.fold(BigDecimal.ZERO) { total, line -> total + line.lineTotal },
    )

    private suspend fun mandar(
        venueId: String,
        sesion: TableSession.Active,
        ronda: PendingRoundCart.RondaEnCamino,
        intentId: String,
    ): Desenlace {
        val resultado = repository.addItems(venueId, sesion.orderId, ronda.items, sesion.version, intentId, describir(sesion, ronda))
        val detalle = resultado.getOrElse { error ->
            if (error is RondaNoGuardadaException) return devolver(ronda, error)
            // El rechazo ya está guardado en «Acciones rechazadas». Sólo sale de ahí si el mesero lo tiene enfrente, en «Por enviar».
            if (!seVe(ronda)) {
                pendingCart.terminar(ronda)
                return Desenlace.Rechazada
            }
            // Primero sale de ahí: si la base no deja, se queda en ese solo lugar y no regresa también a «Por enviar» (Codex r7 #5).
            val salio = try {
                syncOutbox.dismissRejected(venueId, intentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "⚠️ [Tables] La ronda rechazada se queda en «Acciones rechazadas»")
                false
            }
            if (salio) return devolver(ronda, error)
            pendingCart.terminar(ronda)
            return Desenlace.Rechazada
        }
        if (tableSession.current()?.orderId == ronda.cuenta) tableSession.updateVersion(detalle.version)
        val encolada = TablesRepository.wasQueuedOffline(detalle)
        if (encolada) anotarValor(ronda, intentId)
        pendingCart.terminar(ronda, enLaColaComo = intentId.takeIf { encolada })
        return if (encolada) Desenlace.Encolada else Desenlace.Enviada
    }

    private fun devolver(ronda: PendingRoundCart.RondaEnCamino, error: Throwable): Desenlace {
        pendingCart.devolver(ronda)
        return Desenlace.Devuelta(error)
    }

    /** «Mesa 5 · 2 × Café, 1 × Té»: con esto se reconoce en «Acciones rechazadas» aunque el mesero ya esté en otra mesa. */
    private fun describir(sesion: TableSession.Active, ronda: PendingRoundCart.RondaEnCamino) = listOfNotNull(
        sesion.tableNumber?.let(::etiquetaDeMesa),
        ronda.lineas.joinToString { "${it.quantity} × ${it.name}" },
    ).joinToString(" · ")

    /**
     * La cuenta que alguien tiene enfrente y puede editar, o `null`. Lo dice la pantalla mientras está al frente: que exista no basta, puede
     * estar debajo del recibo de otro cobro, ser de otro mesero o haber salido al PIN (Codex r6 #3, r7 #4).
     */
    var cuentaALaVista: () -> String? = { null }

    private fun seVe(ronda: PendingRoundCart.RondaEnCamino) = cuentaALaVista() == ronda.cuenta
}

/** La terminal no pudo guardar la ronda en su cola: no salió de aquí y hay que volver a tocar «Enviar ronda». */
class RondaNoGuardadaException(cause: Throwable) : Exception("No se pudo guardar la ronda en esta terminal. Vuelve a enviarla.", cause)
