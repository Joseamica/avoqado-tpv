package com.jaac.avoqado_tpv.core.remotepayment

import com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 🔴 Pieza D (22-sep-2026) — el aviso de «cobro sin confirmar» que NADIE podía quitar.
 *
 * Medido en hardware, en una Nexgo N86: llevaba **25 horas** mostrando «Quedó un cobro de $50.00 sin confirmar»,
 * con el contador subiendo. Los tres lados decían cosas distintas:
 *
 *  · **servidor** → la solicitud estaba `FAILED / OPERATOR_RECONCILED_NO_CHARGE`: resuelta el día anterior;
 *  · **bandeja** → `PROCESSING`, como si siguiera en curso;
 *  · **libreta** → CERO intentos de esa solicitud.
 *
 * El repo ya describía ese estado («una fila PROCESSING sin intento correlacionado requiere conciliación
 * explícita»), pero no había con qué: toda la recuperación pregunta por INTENTO, y esa fila no tiene intento.
 * El cajero veía un aviso permanente sobre dinero ya conciliado y «Revisar» sólo lo llevaba al historial.
 *
 * Esto es esa conciliación, y sólo eso: pregunta al servidor por la SOLICITUD y cierra la fila **únicamente**
 * cuando él la declara resuelta.
 *
 * 🔴 Lo que NO hace, a propósito:
 *  · no libera nada por antigüedad — el plazo nunca acredita ausencia de cobro;
 *  · no toca filas con un intento que no esté DESCARTADA — ésas las resuelve la libreta, que sabe de dinero (D8: con uno DESCARTADA
 *    ya terminó; si trae dinero, su obligación sigue contando aparte en Caja);
 *  · no interpreta un 404, un error de red ni una respuesta sin `resuelta` como «no se cobró»: se conserva la fila.
 *
 * Hito 3 (motor propio): si el SERVIDOR ya registró el cobro (COMPLETED con su pago), la cierra con él ([cerrarConElCobroDelServidor]).
 *
 * Es de sólo lectura contra el servidor e idempotente: repetirla sobre una fila ya cerrada no hace nada.
 */
@Singleton
class BandejaServerRecovery @Inject constructor(
    private val dao: RemotePaymentRequestDao,
    private val api: TerminalAttemptApiService,
) {
    /** Hito 3 (POS → TPV): para cerrar con su cobro una venta del motor que el SERVIDOR registró solo. Por setter, como en `RemotePaymentInbox`. */
    @set:Inject var bandeja: dagger.Lazy<RemotePaymentInbox>? = null
    @set:Inject var evidenciaEnElFolio: dagger.Lazy<EvidenciaEnElFolio>? = null

    /**
     * @param sinRespuesta sin respuesta HTTP: repite la pasada del worker a los 31 s.
     * @param conErrorDelServidor un 5xx (M-2): para el cajero es «sin conexión», porque el POS tampoco podrá responder; el worker no
     * lo repite, igual que un 5xx de la consulta por intento (sólo gasta el turno), para no insistirle a un servidor con problemas.
     */
    data class Resultado(val consultadas: Int, val conciliadas: Int, val sinRespuesta: Int, val conErrorDelServidor: Int = 0)

    /**
     * El SERVIDOR ya registró el cobro de una venta del motor que aquí quedó en duda: la solicitud se cierra con él y el folio guarda su pago, así
     * no lo vuelve a mandar ni estorba en Caja (la que sí se oyó aprobar se manda igual, hasta tener su recibo: `Libreta.faltaSuRegistro`).
     * 1 = cerrada. Sin una venta del motor, 0: la resuelve la libreta por intento, como hoy.
     */
    private suspend fun cerrarConElCobroDelServidor(venueId: String, requestId: String, paymentId: String, now: Long): Int {
        val folios = dao.foliosDelMotor(requestId)
        // Con dos sin negativo no se sabe cuál cobró: no se le cuelga el pago a ninguno, pero la solicitud sí quedó cobrada.
        val cobrado = folios.singleOrNull { it.estado !in NEGATIVOS_DEL_MOTOR }
        val folio = cobrado ?: folios.lastOrNull() ?: return 0
        if (cobrado != null && evidenciaEnElFolio?.get()?.marcar(venueId, folio.attemptId, paymentId, now)?.marca?.isSuccess != true) return 0
        return if (bandeja?.get()?.cerrarConCobro(requestId, folio.attemptId, paymentId) != null) 1 else 0
    }

    private companion object {
        val NEGATIVOS_DEL_MOTOR = setOf("RECHAZADO", "NO_SALIO", "NO_SE_COBRO")
    }

    /**
     * [soloLaSolicitud]: el banner pregunta por una a la vez, para que una lenta no tape a las demás. Pasa aunque no esté entre las 20 de
     * la página, porque cerrar sigue revalidando dentro del UPDATE que sea huérfana, de este negocio y que esté PROCESSING.
     */
    suspend fun conciliar(venueId: String, now: Long = System.currentTimeMillis(), soloLaSolicitud: String? = null): Resultado {
        var consultadas = 0
        var conciliadas = 0
        var sinRespuesta = 0
        var conErrorDelServidor = 0

        val candidatas = soloLaSolicitud?.let { listOf(HuerfanaDeBandeja(it, now)) }
            ?: runCatching { dao.candidatasHuerfanas(venueId) }.getOrDefault(emptyList())
        for (fila in candidatas) {
            try {
                val respuesta = api.getRequestStatus(venueId, fila.requestId)
                if (respuesta.code() >= 500) conErrorDelServidor++ else consultadas++
                if (!respuesta.isSuccessful) {
                    // 404, 403, 5xx: nada acredita nada. La fila se conserva con su aviso, que es lo honesto.
                    // Codex r6 (P2-11): pero se manda al final de la fila, o 20 filas con un 404 permanente dejarían
                    // sin consultar nunca a la 21.
                    Timber.d("🧾 [BandejaD] %s ⇒ HTTP %d: la fila se conserva", fila.requestId, respuesta.code())
                    dao.estamparConsultaHuerfana(fila.requestId, venueId, now)
                    continue
                }
                val cuerpo = respuesta.body()
                val status = runCatching { cuerpo?.request?.get("status")?.asString }.getOrNull()
                val failureCode = runCatching { cuerpo?.request?.get("failureCode")?.asString }.getOrNull()
                val paymentId = runCatching { cuerpo?.request?.get("paymentId")?.asString }.getOrNull()
                val cerradas = when {
                    // Hito 3: `resuelta` sólo acredita que NO se cobró. Una solicitud cobrada llega COMPLETED, con su pago y `resuelta = false`.
                    status == "COMPLETED" && paymentId != null -> cerrarConElCobroDelServidor(venueId, fila.requestId, paymentId, now)
                    // Sólo `resuelta = true` autoriza cerrar con un negativo. Un cuerpo sin ese campo (servidor anterior a la pieza D)
                    // se comporta como antes: no se toca nada.
                    status != null && cuerpo?.resuelta == true -> dao.conciliarHuerfanaConElServidor(fila.requestId, venueId, status, failureCode, now)
                    else -> 0
                }
                if (cerradas != 1) dao.estamparConsultaHuerfana(fila.requestId, venueId, now)
                if (cerradas == 1) {
                    conciliadas++
                    Timber.w(
                        "🧾 [BandejaD] %s conciliada con el servidor (%s/%s): el aviso de «cobro sin confirmar» se apaga",
                        fila.requestId, status, failureCode ?: "-",
                    )
                }
            } catch (cancelada: CancellationException) {
                throw cancelada
            } catch (error: Exception) {
                sinRespuesta++
                Timber.w(error, "🧾 [BandejaD] sin respuesta para %s — la fila se conserva", fila.requestId)
                // Codex r7 (P2-9): también aquí va al final de la fila. Sin esto, veinte respuestas que revientan siempre
                // (al deserializar, por ejemplo) quedaban primeras para siempre y la 21 no se consultaba nunca.
                try {
                    dao.estamparConsultaHuerfana(fila.requestId, venueId, now)
                } catch (cancelada: CancellationException) {
                    throw cancelada
                } catch (_: Exception) {
                }
            }
        }
        if (consultadas + sinRespuesta + conErrorDelServidor > 0) {
            Timber.i("🧾 [BandejaD] pasada | consultadas=%d conciliadas=%d sinRespuesta=%d 5xx=%d", consultadas, conciliadas, sinRespuesta, conErrorDelServidor)
        }
        return Resultado(consultadas, conciliadas, sinRespuesta, conErrorDelServidor)
    }
}
