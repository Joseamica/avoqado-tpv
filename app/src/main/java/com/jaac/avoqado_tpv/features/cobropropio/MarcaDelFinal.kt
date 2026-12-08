package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.libreta.AlTerminarUnaVenta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.FINALES_DE_VENTA
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_AUTORIZANDO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_DESCARTADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_HOST_RESPONDIO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_INDETERMINADO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_KERNEL_ACTIVO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_PREPARANDO
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * V12 v4: la marca que cada final de una VENTA del motor deja en su fila de la app (`payment_attempts`), y el compromiso de
 * reversarla, que suelta la venta. Es el gancho de `Libreta.sobre`: corre DENTRO de la transacción de la libreta, así que la
 * marca y la escritura del motor entran o se revierten juntas. Por eso sólo usa los gemelos BLOQUEANTES del DAO: nada `suspend`,
 * ningún candado, red ni WorkManager.
 *
 * Nunca lanza por el estado de una fila: con 0 filas (otro estado, evidencia del SERVIDOR, sin fila) avisa con `Timber.w` y sigue,
 * porque el barrido de la libreta corre en UNA transacción y una fila no debe deshacer las demás. Sólo una falla real de la base
 * se propaga y revierte la escritura con ella; la del compromiso tampoco: la contabilidad de la app nunca impide que el motor se
 * comprometa a reversar.
 */
@Singleton
class MarcaDelFinal @Inject constructor(private val dao: PaymentAttemptDao) : AlTerminarUnaVenta {

    override fun alTerminar(previa: IntentoEntity?, nueva: IntentoEntity) {
        val folio = nueva.attemptId
        val now = System.currentTimeMillis()
        if (nueva.estado !in FINALES_DE_VENTA) {
            // Task 6: «se compromete a reversar» = deja «sin reverso» (NINGUNO o PENDIENTE); salir con PENDIENTE no lo es.
            if (previa != null && previa.reverso in SIN_REVERSO && nueva.reverso !in SIN_REVERSO) soltarParaReversar(folio, now)
            return
        }
        // Un final que además estrena reverso manda el renglón del final.
        val n = when (nueva.estado) {
            EstadoDelIntento.APROBADO -> aprobado(nueva, now)
            EstadoDelIntento.RECHAZADO -> dao.casHostRespondedAhora(folio, ORIGEN, STATE_DESCARTADA, now, null, null, null, false)
            EstadoDelIntento.NO_SALIO -> descartar(folio, now, "motor_no_salio:" + nueva.motivoNoSalio?.name)
            EstadoDelIntento.NO_SE_COBRO -> descartar(folio, now, "motor_reverso_confirmado")
            EstadoDelIntento.NO_SE -> descartar(folio, now, "motor_no_se")
            else -> 0 // un final sin renglón en V12: no se inventa
        }
        if (n == 0) noEntro(nueva.estado.name, folio)
    }

    /** Aprobado: la respuesta del banco y, sólo si entró, la tarjeta y el regreso del lector (B1: ya no vuelve al banco). */
    private fun aprobado(v: IntentoEntity, now: Long): Int {
        val n = dao.casHostRespondedAhora(
            v.attemptId, ORIGEN, STATE_HOST_RESPONDIO, now, v.operationNumber?.toString(), v.attemptId, v.autorizacion, true,
        )
        if (n == 1) {
            val tarjeta = tarjetaDelAprobado(v.marca, v.bin, v.ultimos4)
            dao.casWithCardDetailsAhora(
                v.attemptId, listOf(STATE_HOST_RESPONDIO), STATE_HOST_RESPONDIO, now,
                tarjeta.maskedPan, tarjeta.cardBrand.name, tarjeta.entryMode.name,
            )
            dao.marcarSdkRegresoAhora(v.attemptId, now)
        }
        return n
    }

    /** r2 #2: con el compromiso, el aparato y la Caja quedan libres; la fila ya no la cierra su final (dará 0 filas). */
    private fun soltarParaReversar(folio: String, now: Long) {
        val n = runCatching { descartar(folio, now, "motor_reversando") }.getOrElse {
            Timber.w(it, "🧾 [Motor] el compromiso de reversar no soltó la venta | folio=…%s", folio.takeLast(4))
            return
        }
        if (n == 0) noEntro("COMPROMISO", folio)
    }

    private fun descartar(folio: String, now: Long, motivo: String) = dao.casWithErrorAhora(folio, ORIGEN, STATE_DESCARTADA, now, motivo)

    private fun noEntro(que: String, folio: String) = Timber.w("🧾 [Motor] la marca no entró: %s | folio=…%s", que, folio.takeLast(4))

    private companion object {
        /** El origen aceptado para todos los renglones de V12 v4. */
        val ORIGEN = listOf(STATE_PREPARANDO, STATE_KERNEL_ACTIVO, STATE_AUTORIZANDO, STATE_INDETERMINADO)
        /** La regla de la libreta (Task 6): `PENDIENTE` no es un reverso empezado (la de la libreta es `internal` a su módulo). */
        val SIN_REVERSO = setOf(EstadoDelReverso.NINGUNO, EstadoDelReverso.PENDIENTE)
    }
}
