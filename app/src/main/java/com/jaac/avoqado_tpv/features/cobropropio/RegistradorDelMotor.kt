package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.FallaPasajera
import com.avoqado.cobropropio.libreta.FilaIlegible
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import kotlinx.coroutines.CoroutineScope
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
     * El pago del SERVIDOR y su recibo, o null si no llegó a tiempo (la pantalla dice «quedó en cola… se completará solo»: el folio
     * sigue `PENDIENTE` y la recuperación lo registra con la misma llave). Arreglo r3 (B1, B3), en tres pasos:
     *  1. un registro de este folio que ya terminó en este proceso ([LedgerApprovalRecovery.registroReciente]) contesta, con recibo;
     *  2. si no, se une al registro en vuelo del folio, lo haya empezado la pasada, el cierre de Caja o nadie (entonces lo arranca,
     *     [LedgerApprovalRecovery.registrarFolio]), y lo espera TODO el [tope]. Dejar de esperar nunca lo cancela;
     *  3. si no trajo nada (null o venció el tope): otra vez lo ya terminado y, si no hay, la fila, leída a lo más
     *     [TOPE_DE_LA_LECTURA_MS] y fuera de quien espera. `REGISTRADO` contesta de la fila (sin recibo); si no, null y el registro
     *     sigue en el alcance del proceso.
     * Tarda a lo más [tope] + [TOPE_DE_LA_LECTURA_MS] (31 s con los de producción); ningún paso espera una lectura sin tope.
     */
    suspend fun registrarYa(folio: AttemptId): RegistroDelFolio? {
        recovery.registroReciente(folio)?.let { return it }
        withTimeoutOrNull(tope) { recovery.registrarFolio(libreta, folio, System.currentTimeMillis()) }?.let { return it }
        recovery.registroReciente(folio)?.let { return it }
        val fila = withTimeoutOrNull(TOPE_DE_LA_LECTURA_MS) { leer(folio) }
        return fila?.takeIf { it.registro == EstadoDelRegistro.REGISTRADO }?.let { RegistroDelFolio(it.servidorPagoId.orEmpty(), null) }
    }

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

        /** Arreglo r3: la lectura de la fila tras el [TOPE_MS] (paso 3 de [registrarYa]); una base que no contesta no lo estira más. */
        const val TOPE_DE_LA_LECTURA_MS = 1_000L
    }
}

/** DP7: el pago que registró el SERVIDOR y el mismo [PaymentReceipt] que devuelve `FastPaymentRecorder` (null si ya estaba registrado). */
data class RegistroDelFolio(val paymentId: String, val recibo: PaymentReceipt?)
