package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.FallaPasajera
import com.avoqado.cobropropio.libreta.FilaIlegible
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Task 7 (DP7, §8.2): el registro EN VIVO de un aprobado del motor, el mismo camino que la recuperación
 * ([LedgerApprovalRecovery.recoverDelMotor]): `/fast` o su cuenta, con el folio como llave y referencia, y la fila queda `REGISTRADO`.
 * Lo llama el PVM tras un «Cobrado» del motor (Task 16).
 */
class RegistradorDelMotor(
    private val libreta: Libreta,
    private val recovery: LedgerApprovalRecovery,
    private val tope: Long = TOPE_MS,
    /** Arreglo r5 (R5.9): dónde corre la lectura final (paso 2); las pruebas lo controlan. */
    private val lectura: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * El pago del SERVIDOR y su recibo, o null si no llegó a tiempo (la pantalla dice «quedó en cola… se completará solo»: el folio
     * sigue `PENDIENTE` y la recuperación lo registra con la misma llave). Arreglo r4 (la fila manda), en tres pasos:
     *  1. se une al registro en vuelo del folio, lo haya empezado la pasada, el cierre de Caja o nadie (entonces lo arranca,
     *     [LedgerApprovalRecovery.registrarFolio]), y lo espera TODO el [tope]. Dejar de esperar nunca lo cancela;
     *  2. SIEMPRE termina leyendo la fila, a lo más [TOPE_DE_LA_LECTURA_MS] y fuera de quien espera: `REGISTRADO` contesta con su pago
     *     y el recibo que se guardó en la misma escritura ([LedgerApprovalRecovery.reciboDeLaFila]); si no, null;
     *  3. sólo si esa lectura falla, no encuentra la fila o no contesta a tiempo, lo que trajo el paso 1 (puede ser null).
     * Arreglo r5 (R5.3): el recibo de la fila se arma DENTRO de la lectura acotada, no después.
     * hz:6e9bf65f:D8: una fila `REGISTRADO` sin recibo (la registró la evidencia del SERVIDOR) también es null: sin su ticket la pantalla no la da
     * por completa, y nunca la pinta en ceros. El paso 1 manda ese registro otra vez, y con él llega el recibo.
     * Tarda a lo más [tope] + [TOPE_DE_LA_LECTURA_MS] (31 s con los de producción); ningún paso espera una lectura sin tope.
     */
    suspend fun registrarYa(folio: AttemptId): RegistroDelFolio? {
        val delRegistro = withTimeoutOrNull(tope) { recovery.registrarFolio(libreta, folio, System.currentTimeMillis()) }
        return (withTimeoutOrNull(TOPE_DE_LA_LECTURA_MS) { leer(folio) } ?: return delRegistro).registro
    }

    /** Lo que dijo la fila: su registro, o null si no está `REGISTRADO` o no trae su recibo. */
    private class Leida(val registro: RegistroDelFolio?)

    /**
     * Fuera del alcance de quien espera: una lectura que se cuelga (la base ocupada) no detiene el tope (C1 b). null si la fila no
     * está o no se pudo leer.
     */
    private suspend fun leer(folio: AttemptId): Leida? = CoroutineScope(lectura).async {
        try {
            libreta.buscar(folio)?.let { f ->
                Leida(
                    f.takeIf { it.registro == EstadoDelRegistro.REGISTRADO }?.let(LedgerApprovalRecovery::reciboDeLaFila)
                        ?.let { RegistroDelFolio(f.servidorPagoId.orEmpty(), it) },
                )
            }
        } catch (e: FilaIlegible) {
            null
        } catch (e: FallaPasajera) {
            null // Task 9: la base no contestó; como antes, «quedó en cola» y la recuperación lo registra
        }
    }.await()

    companion object {
        /**
         * El `callTimeout` del cliente que manda `/fast` (`@PaymentClient`, 12 s, `NetworkModule.providePaymentOkHttpClient`) más el
         * margen de las escrituras. Hito 3: la primera toma repite un tropiezo de la red y puede pasar de aquí; la pantalla sigue y el
         * registro termina solo. Sin medir en la PAX.
         */
        const val TOPE_MS = 30_000L

        /** Arreglo r3: la lectura final de la fila (paso 2 de [registrarYa]); una base que no contesta no lo estira más. */
        const val TOPE_DE_LA_LECTURA_MS = 1_000L
    }
}

/**
 * DP7: el pago que registró el SERVIDOR y el mismo [PaymentReceipt] que devuelve `FastPaymentRecorder` (arreglo r4: leído de la fila).
 */
data class RegistroDelFolio(val paymentId: String, val recibo: PaymentReceipt)
