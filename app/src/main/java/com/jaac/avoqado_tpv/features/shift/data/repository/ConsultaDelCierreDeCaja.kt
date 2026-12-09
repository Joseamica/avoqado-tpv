package com.jaac.avoqado_tpv.features.shift.data.repository

import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.FalloDelRegistro
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.remotepayment.BandejaServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 🔒 D3 («ninguna duda de cobro sin salida», QA 2-nov): al intentar cerrar el turno, primero se PREGUNTA.
 *
 * Tras declarar «no se cobró» en el POS, el intento seguía en duda hasta una pasada del worker que nadie dispara (23 min medidos en
 * la PAX): la pasada respeta el espaciado de E3 (10 min × 2^consultas). Caja decía «Consúltala» y no había dónde. Aquí se pregunta
 * con lo mismo que «Consultar»: [LedgerServerRecovery.recoverOne] sin estampar, que no mira el espaciado ni gasta el turno, y
 * [BandejaServerRecovery.conciliar] para las solicitudes sin intento (lo mismo que hace el worker). No hay otra consulta, ni otro
 * espaciado, ni otra regla: el dinero, el veto y la declaración de una persona los siguen decidiendo los CAS de siempre.
 *
 * Task 11 (DP4): los folios del motor (`MOTOR`) no se le preguntan a [LedgerServerRecovery]: se registran con
 * [LedgerApprovalRecovery.recoverDelMotor] ([aprobados]), que no autoriza nada, sólo registra lo ya aprobado.
 */
@Singleton
class ConsultaDelCierreDeCaja(
    private val recuperacion: LedgerServerRecovery,
    private val bandeja: BandejaServerRecovery,
    private val socket: dagger.Lazy<SocketManager>,
    /** Registra los aprobados del motor y lee sus filas. Sin cablear (null) no hace nada (pruebas de antes). */
    private val aprobados: () -> LedgerApprovalRecovery? = { null },
) {
    @Inject constructor(
        recuperacion: LedgerServerRecovery,
        bandeja: BandejaServerRecovery,
        socket: dagger.Lazy<SocketManager>,
        aprobados: dagger.Lazy<LedgerApprovalRecovery>,
    ) : this(recuperacion, bandeja, socket, { aprobados.get() })

    /**
     * Pregunta por lo que aparta este cierre, con tope de [TOPE_MS] en total. Sin red no se espera: cada consulta falla al instante,
     * y el WiFi sin salida lo corta el tope. Cortada a media pasada no se pierde nada: lo que se alcanzó a escribir queda y la consulta
     * siguiente pregunta otra vez, sin gastar turnos. Arreglo r2 (B.1): el tope sólo acota la espera del cajero; el registro de un
     * aprobado del motor que esta consulta arrancó o al que se unió sigue en el alcance del proceso y termina solo. Arreglo r3
     * (B2.2): la pasada misma también ([LedgerApprovalRecovery.recoverDelMotor] corre en ese alcance), así que el tope corta aunque
     * una lectura de Room no conteste, y eso cuenta como «sin respuesta». Arreglo r4 (la fila manda): la pasada espera sólo los
     * folios del motor de ESTE cierre, y su «sin respuesta» lo dicen SUS filas al terminar la espera ([sinRespuestaDelMotor]), con
     * una lectura acotada a `RegistradorDelMotor.TOPE_DE_LA_LECTURA_MS`: a lo más 6 s en total.
     *
     * @return true si Avoqado no contestó (sin red, o sin respuesta a tiempo): es lo que el mensaje del cierre tiene que decir.
     *   9e r2 (Codex #5): basta con que UNA consulta falle, aunque otra haya salido bien (la aprobada cuya consulta falló no se
     *   registra sola mientras no haya conexión). 9e r3 (Codex #2): y el corte de [TOPE_MS] también es «sin respuesta», aunque
     *   otra consulta haya contestado antes.
     */
    suspend fun preguntar(venueId: String, pendientes: List<LocalShiftObligation>): Boolean {
        val delMotor = pendientes.filter { it.owner == OBLIGACION_DEL_MOTOR }.map { it.ownerId }
        var sinRespuesta = false
        val termino = withTimeoutOrNull(TOPE_MS) {
            for (intento in pendientes) {
                if (intento.owner != OBLIGACION_DE_INTENTO) continue
                val lectura = recuperacion.recoverOne(venueId, intento.ownerId, estampar = false)
                if (lectura.sinRespuesta) sinRespuesta = true
                // Como el trigger y el worker: un `success` durable de bandeja recién escrito se le emite al servidor.
                lectura.bandejaResueltaJson?.let(socket.get()::emitDurableTerminalPaymentResult)
            }
            // M-5: lo que el worker hace de todos modos hasta 2 min después. Una duda local que el servidor ya puede soltar (aviso del
            // banco comprobado, sin rastro) no llega a decirle al cajero «llama a soporte». Sin aviso comprobado, el servidor no la suelta.
            if (pendientes.any { it.owner == OBLIGACION_DE_INTENTO }) {
                if (recuperacion.liberarDudasLocales(venueId).sinRespuesta > 0) sinRespuesta = true
            }
            if (pendientes.any { it.owner == OBLIGACION_REMOTA }) {
                val conciliacion = bandeja.conciliar(venueId)
                if (conciliacion.sinRespuesta > 0 || conciliacion.conErrorDelServidor > 0) sinRespuesta = true
            }
            // Task 11 (DP4): los aprobados del motor se registran (no se consultan); se espera lo de SUS folios.
            if (delMotor.isNotEmpty()) aprobados()?.recoverDelMotor(venueId, System.currentTimeMillis(), delMotor)
            true
        } ?: false
        return sinRespuesta || !termino || (delMotor.isNotEmpty() && sinRespuestaDelMotor(delMotor))
    }

    /**
     * Arreglo r4 (la fila manda): «sin respuesta» = alguno de [folios] sigue `PENDIENTE` y su último intento no fue un `RECHAZO`
     * (no contestó, nunca se intentó o sigue en vuelo), o sus filas no se pudieron leer (una lectura acotada). Sólo SUS filas:
     * nunca las de otra sucursal u otro turno.
     */
    private suspend fun sinRespuestaDelMotor(folios: List<String>): Boolean {
        val aprobados = aprobados() ?: return false
        val filas = aprobados.filasDelMotor(folios) ?: return true
        return filas.any { it.registro == EstadoDelRegistro.PENDIENTE && it.registroUltimoFallo != FalloDelRegistro.RECHAZO }
    }

    companion object {
        /** «Pocos segundos»: el cajero está frente a un cargando y S6 contesta en cientos de ms. */
        const val TOPE_MS = 5_000L
        const val OBLIGACION_DE_INTENTO = "ATTEMPT"
        const val OBLIGACION_REMOTA = "REMOTE"
        const val OBLIGACION_DEL_MOTOR = "MOTOR"
    }
}
