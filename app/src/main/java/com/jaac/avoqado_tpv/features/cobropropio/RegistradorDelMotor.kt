package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.FallaPasajera
import com.avoqado.cobropropio.libreta.FilaIlegible
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Task 7 (DP7, §8.2): el registro EN VIVO de un aprobado del motor, el mismo camino que la recuperación
 * ([LedgerApprovalRecovery.recoverDelMotor]): UN POST `/fast` con el folio como llave y referencia, y la fila queda `REGISTRADO`.
 * Lo llama el PVM tras un «Cobrado» del motor (Task 16).
 */
class RegistradorDelMotor(
    private val libreta: Libreta,
    private val recovery: LedgerApprovalRecovery,
    private val tope: Long = TOPE_MS,
) {
    /**
     * El pago del SERVIDOR y su recibo, o null si no llegó en su [tope] (la pantalla dice «quedó en cola… se completará solo»: el
     * folio sigue `PENDIENTE` y la recuperación lo registra con la misma llave). Un folio ya `REGISTRADO` contesta de la fila, sin
     * POST y sin recibo. Arreglo r2 (B.1): espera el registro en vuelo del folio, lo haya empezado esta pantalla, la pasada o el
     * cierre de Caja ([LedgerApprovalRecovery.registrarFolio]); con el de otro, igual recibe su recibo. Al vencer el tope deja de
     * esperar y el registro sigue en el alcance del proceso: nunca se cancela desde aquí.
     */
    suspend fun registrarYa(folio: AttemptId): RegistroDelFolio? {
        // Revisión final C1 (b): las lecturas y el POST caben en un solo [tope]; su último tramo (a lo más [ESPERA_DEL_RECIBO_MS])
        // queda para el recibo de un registro que ya se guardó. Al vencer, null: «Cobrado» sin recibo y la recuperación lo termina.
        val reserva = minOf(ESPERA_DEL_RECIBO_MS, tope / 4)
        val trabajo = CoroutineScope(Dispatchers.IO).async(start = CoroutineStart.LAZY) {
            recovery.registrarFolio(libreta, folio, System.currentTimeMillis())
        }
        try {
            withTimeoutOrNull(tope - reserva) {
                val fila = leer(folio) ?: return@withTimeoutOrNull Listo(null)
                // Concern 1: primero el registro que ya terminó en este proceso (con su recibo); la fila, si no está a la mano.
                if (fila.registro == EstadoDelRegistro.REGISTRADO) return@withTimeoutOrNull Listo(desdeLaFila(folio, fila))
                Listo(trabajo.await())
            }?.let { return it.registro }
            if (!trabajo.isActive && !trabajo.isCompleted) return null // nunca salió el POST (la lectura no contestó)
            // Task 16 (rutas B4): si el tope vence DESPUÉS del commit de REGISTRADO, la pantalla espera su recibo y no dice «quedó
            // en cola» de un pago que ya quedó.
            var despues: com.avoqado.cobropropio.libreta.IntentoEntity? = null
            return withTimeoutOrNull(reserva) {
                despues = leer(folio)
                if (despues?.registro != EstadoDelRegistro.REGISTRADO) null else trabajo.await()
            } ?: despues?.takeIf { it.registro == EstadoDelRegistro.REGISTRADO }?.let { desdeLaFila(folio, it) }
        } finally {
            trabajo.cancel() // sólo esta espera: el registro vive en el alcance del proceso y termina solo (arreglo r2, B.1)
        }
    }

    private class Listo(val registro: RegistroDelFolio?)

    /** Un folio ya `REGISTRADO`: el registro reciente de este proceso con su recibo, o de la fila sin recibo (reinicio, ya venció). */
    private fun desdeLaFila(folio: AttemptId, fila: com.avoqado.cobropropio.libreta.IntentoEntity) =
        recovery.registroReciente(folio) ?: RegistroDelFolio(fila.servidorPagoId.orEmpty(), null)

    /** Fuera del alcance de quien espera: una lectura que se cuelga (la base ocupada) no detiene el tope (C1 b). */
    private suspend fun leer(folio: AttemptId) = CoroutineScope(Dispatchers.IO).async {
        try {
            libreta.buscar(folio)
        } catch (e: FilaIlegible) {
            null
        } catch (e: FallaPasajera) {
            null // Task 9: la base no contestó; como antes, «quedó en cola» y la recuperación lo registra
        }
    }.await()

    companion object {
        /** El `callTimeout` de la API (25 s) más el margen de las escrituras: así contesta antes el propio registro. Sin medir en la PAX. */
        const val TOPE_MS = 30_000L

        /** El último tramo del tope, con la fila ya `REGISTRADO`: lo que falta es construir el recibo, no otra red. */
        const val ESPERA_DEL_RECIBO_MS = 1_000L
    }
}

/** DP7: el pago que registró el SERVIDOR y el mismo [PaymentReceipt] que devuelve `FastPaymentRecorder` (null si ya estaba registrado). */
data class RegistroDelFolio(val paymentId: String, val recibo: PaymentReceipt?)
