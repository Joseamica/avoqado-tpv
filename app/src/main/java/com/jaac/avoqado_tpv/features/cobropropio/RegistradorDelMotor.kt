package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.FallaPasajera
import com.avoqado.cobropropio.libreta.FilaIlegible
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Task 7 (DP7, §8.2): el registro EN VIVO de un aprobado del motor, el mismo camino que la recuperación
 * ([LedgerApprovalRecovery.recoverDelMotor]): UN POST `/fast` con el folio como llave y referencia, y la fila queda `REGISTRADO`.
 * Nadie de producción lo llama todavía (el PVM lo conecta en la Task 16).
 */
class RegistradorDelMotor(
    private val libreta: Libreta,
    private val recovery: LedgerApprovalRecovery,
    private val tope: Long = TOPE_MS,
) {
    /**
     * El pago del SERVIDOR y su recibo, o null si no llegó en su [tope] (la pantalla dice «quedó en cola… se completará solo»: el
     * folio sigue `PENDIENTE` y la recuperación lo registra con la misma llave). Un folio ya `REGISTRADO` contesta de la fila, sin
     * POST y sin recibo.
     */
    suspend fun registrarYa(folio: AttemptId): RegistroDelFolio? {
        val fila = withContext(Dispatchers.IO) {
            try {
                libreta.buscar(folio)
            } catch (e: FilaIlegible) {
                null
            } catch (e: FallaPasajera) {
                null // Task 9: la base no contestó; como antes, «quedó en cola» y la recuperación lo registra
            }
        } ?: return null
        if (fila.registro == EstadoDelRegistro.REGISTRADO) return RegistroDelFolio(fila.servidorPagoId.orEmpty(), null)
        return withTimeoutOrNull(tope) { recovery.registrarFolio(libreta, folio, System.currentTimeMillis()) }
    }

    companion object {
        /** El `callTimeout` de la API (25 s) más el margen de las escrituras: así contesta antes el propio registro. Sin medir en la PAX. */
        const val TOPE_MS = 30_000L
    }
}

/** DP7: el pago que registró el SERVIDOR y el mismo [PaymentReceipt] que devuelve `FastPaymentRecorder` (null si ya estaba registrado). */
data class RegistroDelFolio(val paymentId: String, val recibo: PaymentReceipt?)
