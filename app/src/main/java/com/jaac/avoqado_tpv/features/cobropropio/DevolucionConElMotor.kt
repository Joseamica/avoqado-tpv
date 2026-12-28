package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.SolicitudDeCancelacion
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.LibretaDao
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.Ocupacion
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordAngelPayRefundUseCase.Companion.mensajeDelCandado
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** Lo que lee la cajera de un reembolso con el motor. Una tarjeta sólo se reembolsa a la tarjeta (founder, 30-sep): ninguno sugiere efectivo. */
internal object TextosDeLaDevolucion {
    const val PREPARANDO = "Preparando reembolso..."
    const val ACERCA_LA_MISMA = "Acerca la misma tarjeta con la que se pagó. No la insertes."
    /** A los 6 s sin leer ninguna: no se sabe si la insertaron, y por eso pregunta. */
    const val LA_INSERTASTE = "¿La insertaste? Sácala y acércala"
    const val AUTORIZANDO = "Autorizando reembolso..."
    const val NO_SE_PUDO_PREPARAR = "No se pudo preparar el reembolso. No se devolvió nada."
    const val YA_TIENE_UNO = "Esta venta ya tiene un reembolso. Con tarjeta sólo se puede reembolsar completa."
    const val YA_SE_REEMBOLSO = "Esta venta ya se reembolsó."
    const val VERIFICANDO = "Estamos verificando el reembolso de esta venta. No lo repitas."
    const val EN_OTRA_TERMINAL = "Esta venta se cobró en otra terminal. Haz el reembolso ahí."
    const val NO_DESDE_AQUI = "Esta venta no se puede reembolsar desde esta terminal. Escríbenos para regresarla a la tarjeta."
    const val OTRA_TARJETA = "Necesitamos la misma tarjeta con la que se pagó. No se devolvió nada."
    const val NO_ADMITIDA =
        "La terminal no aceptó esa tarjeta para el reembolso. No se devolvió nada. Acércala otra vez, o escríbenos para regresar el dinero a la tarjeta."
    const val EL_BANCO_YA_CERRO =
        "El banco ya cerró esta venta y no se puede reembolsar desde la terminal. No se devolvió nada. Escríbenos para regresarla a la tarjeta."
    const val EL_BANCO_YA_LA_CANCELO = "El banco dice que esta venta ya se canceló. No reembolses nada más y escríbenos."
    const val NO_SE_PUDO = "No se pudo reembolsar. No se devolvió nada."
    const val NO_LO_ACEPTO = "El banco no aceptó el reembolso. No se devolvió nada."
    const val SIN_CONEXION = "Sin conexión. No se devolvió nada."
    const val NO_SE_HIZO = "No se hizo el reembolso."

    /** Se acabó la espera: nadie la acercó, o la insertaron, y así no se lee. */
    const val NO_LA_ACERCARON = "No se hizo el reembolso: toca «Reintentar» y acerca la tarjeta, no la insertes"

    /** El lector se colgó antes de mandar nada al banco: hasta reiniciar la app, cualquier otro intento termina igual. */
    const val NECESITA_REINICIARSE = "No se hizo el reembolso: la terminal necesita reiniciarse"
}

/** ¿Esta terminal puede devolver esa venta con el motor? */
internal sealed interface VentaParaDevolver {
    data class Lista(val folio: AttemptId) : VentaParaDevolver
    data class No(val texto: String) : VentaParaDevolver
}

/**
 * La venta del motor de [pedido] en la libreta de esta terminal: por su folio (la referencia del cobro) o por el id con que se registró. El motor
 * sólo cancela completa y con la libreta que la cobró. Bloqueante.
 */
internal fun ventaParaDevolver(dao: LibretaDao, pedido: PaymentContext.RefundPayment): VentaParaDevolver {
    val venta = ventaDelPedido(dao, pedido)
        ?: return VentaParaDevolver.No(if (esFolioDelMotor(pedido.originalReferenceNumber)) TextosDeLaDevolucion.EN_OTRA_TERMINAL else TextosDeLaDevolucion.NO_DESDE_AQUI)
    devolucionQueEstorba(dao, venta)?.let { return VentaParaDevolver.No(it) }
    if (pedido.alreadyRefunded.signum() > 0) return VentaParaDevolver.No(TextosDeLaDevolucion.YA_TIENE_UNO)
    val total = venta.importeCentavos.toBigDecimal().movePointLeft(2)
    if (pedido.amount.compareTo(total) != 0) return VentaParaDevolver.No(TextosDeLaDevolucion.NO_DESDE_AQUI)
    return VentaParaDevolver.Lista(AttemptId(venta.attemptId))
}

/** Con el lector del SDK: el motor ya devolvió esa venta o no sabe si la devolvió. `null` = no estorba. Bloqueante. */
internal fun devolucionDelMotorQueEstorba(dao: LibretaDao, pedido: PaymentContext.RefundPayment): String? =
    ventaDelPedido(dao, pedido)?.let { devolucionQueEstorba(dao, it) }

private fun ventaDelPedido(dao: LibretaDao, pedido: PaymentContext.RefundPayment): IntentoEntity? =
    (pedido.originalReferenceNumber?.let(dao::buscar) ?: dao.ventaDelPago(pedido.originalPaymentId)?.let(dao::buscar))
        ?.takeIf { it.operacion == Operacion.VENTA }

private fun devolucionQueEstorba(dao: LibretaDao, venta: IntentoEntity): String? {
    val estados = dao.cancelacionesDe(venta.attemptId).map { it.estado }
    return when {
        EstadoDelIntento.CANCELADA in estados -> TextosDeLaDevolucion.YA_SE_REEMBOLSO
        estados.any { it == EstadoDelIntento.ANOTADO || it == EstadoDelIntento.ENVIADO || it == EstadoDelIntento.NO_SE } -> TextosDeLaDevolucion.VERIFICANDO
        else -> null
    }
}

/** Lo único que la pantalla dice al final de una devolución del motor. */
internal sealed interface FinalDeLaDevolucion {
    /** El banco devolvió y el renglón por registrar ya está en la cola ([guardarLaDevolucion]). */
    data object Hecha : FinalDeLaDevolucion
    /** La cajera la cortó y nada salió al banco: la pantalla se va, sin error. */
    data object Cortada : FinalDeLaDevolucion
    data class No(val texto: String, val reintentar: Boolean) : FinalDeLaDevolucion
}

/** Manda la fila ya guardada; el evento sólo cuenta si la fila no dice `CANCELADA`. Sin un final claro, es duda y no se repite. */
internal fun finalDeLaDevolucion(evento: EventoDeCobro?, fila: IntentoEntity?): FinalDeLaDevolucion {
    if (fila?.estado == EstadoDelIntento.CANCELADA) return FinalDeLaDevolucion.Hecha
    fun no(texto: String, reintentar: Boolean) = FinalDeLaDevolucion.No(texto, reintentar)
    fun delBanco(codigo: String?, texto: String) = when (codigo) {
        "TX_024" -> no(TextosDeLaDevolucion.EL_BANCO_YA_CERRO, false)
        "TX_013", "TX_014" -> no(TextosDeLaDevolucion.EL_BANCO_YA_LA_CANCELO, false)
        null -> no(texto, true)
        else -> no("$texto ($codigo)", true)
    }
    return when (evento) {
        is EventoDeCobro.Rechazado -> delBanco(evento.codigo, TextosDeLaDevolucion.NO_LO_ACEPTO)
        is EventoDeCobro.NoSalioAlBanco -> when (evento.motivo) {
            MotivoNoSalio.OTRA_TARJETA -> no(TextosDeLaDevolucion.OTRA_TARJETA, true)
            MotivoNoSalio.NO_ADMITIDA -> no(TextosDeLaDevolucion.NO_ADMITIDA, true)
            MotivoNoSalio.CANCELACION_NO_PERMITIDA -> delBanco(fila?.codigo, TextosDeLaDevolucion.NO_SE_PUDO)
            MotivoNoSalio.CANCELACION_YA_EXISTE -> no(TextosDeLaDevolucion.VERIFICANDO, false)
            MotivoNoSalio.SIN_VENTA_APROBADA, MotivoNoSalio.OTRO_AMBITO -> no(TextosDeLaDevolucion.NO_DESDE_AQUI, false)
            MotivoNoSalio.SIN_RED -> no(TextosDeLaDevolucion.SIN_CONEXION, true)
            MotivoNoSalio.LECTURA_VENCIDA -> no(TextosDeLaDevolucion.NO_LA_ACERCARON, true)
            MotivoNoSalio.LECTOR_COLGADO -> no(TextosDeLaDevolucion.NECESITA_REINICIARSE, false)
            else -> no(TextosDeLaDevolucion.NO_SE_HIZO, true)
        }
        EventoDeCobro.TerminalOcupada, EventoDeCobro.Cortado -> no(TextosDeLaDevolucion.NO_SE_HIZO, true)
        else -> no(TextosDeLaDevolucion.VERIFICANDO, false)
    }
}

/** Tocaron «Cancelar» y nada salió al banco: la pantalla se va sin error, también si la espera se acabó o el lector se colgó en ese mismo instante. */
internal fun finalSiLaCortaron(cortada: Boolean, final: FinalDeLaDevolucion): FinalDeLaDevolucion {
    val nadaSalio = final is FinalDeLaDevolucion.No &&
        final.texto in setOf(TextosDeLaDevolucion.NO_SE_HIZO, TextosDeLaDevolucion.NO_LA_ACERCARON, TextosDeLaDevolucion.NECESITA_REINICIARSE)
    return if (cortada && nadaSalio) FinalDeLaDevolucion.Cortada else final
}

/**
 * Una devolución con el motor, del toque en «Procesar Reembolso» a su final. Corre en el alcance de la app: salir de la pantalla no la deja a medias, y la
 * que el banco ya hizo tiene su registro aunque nadie la esté viendo.
 */
internal class DevolucionConElMotor(
    private val delProceso: MotorDelProceso,
    private val cola: RefundQueueRepository,
    private val turnos: ShiftRepository,
    private val fabrica: (MotorDeCobro) -> CobroConElMotor,
) {
    val folio: AttemptId = AttemptId.nuevo()

    @Volatile private var cortada = false
    @Volatile private var enElMotor: Pair<CobroConElMotor, SolicitudDeCancelacion>? = null

    suspend fun devolver(pedido: PaymentContext.RefundPayment, config: TerminalConfigData?, alPaso: (PasoDelMotor) -> Unit): FinalDeLaDevolucion {
        val final = try {
            preparar(pedido, config) ?: enElMotor!!.let { (cobro, s) -> cobro.devolver(s, alPaso) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Antes de entregarle la solicitud al motor nada salió; después, `CobroConElMotor.devolver` no lanza.
            Timber.e("🧾 [Motor] no se pudo preparar la devolución: %s", e.javaClass.simpleName)
            NO_SE_PUDO_PREPARAR
        }
        return finalSiLaCortaron(cortada, final)
    }

    /** «Cancelar» o salir de la pantalla. El final lo da [devolver]; si ya salió al banco, sigue. */
    suspend fun cortar() {
        cortada = true
        enElMotor?.let { (cobro, s) -> cobro.cortarFolio(s) }
    }

    /** `null` = lista en [enElMotor]. */
    private suspend fun preparar(pedido: PaymentContext.RefundPayment, config: TerminalConfigData?): FinalDeLaDevolucion.No? {
        // Otra devolución del mismo cobro que Avoqado todavía no tiene: el SERVIDOR lo sigue viendo completo.
        cola.unresolvedForPayment(pedido.originalPaymentId).firstOrNull()?.let { return FinalDeLaDevolucion.No(mensajeDelCandado(it), reintentar = false) }
        val venta = when (val v = delProceso.ventaParaDevolver(pedido)) {
            is VentaParaDevolver.No -> return FinalDeLaDevolucion.No(v.texto, reintentar = false)
            is VentaParaDevolver.Lista -> v.folio
        }
        val af = afiliacionDelMotor(config, conBandera = false) ?: return NO_SE_PUDO_PREPARAR
        val motor = delProceso.motor(af) ?: return NO_SE_PUDO_PREPARAR
        // La cuenta es la del motor, que es la única con la que puede cancelar (si la venta fue con otra, contesta `OTRO_AMBITO`).
        val contexto = pedido.copy(merchantAccountId = af.merchantAccountId, blumonSerialNumber = af.serieBlumon, idempotencyKey = folio.valor)
        val caja = turnos.guardarNuevaObligacionDeCaja(pedido.venueId, isRefund = true) { cajaConSuContexto(contexto, it, af.posId) }
        // D-8: lo que no se podría registrar no se empieza.
        if (contextoDeLaDevolucion(caja.contextoJson) == null) return FinalDeLaDevolucion.No(TextosDeLaDevolucion.NO_SE_PUDO_PREPARAR, reintentar = false)
        // El motor puede estar pidiendo su sesión o terminando la venta anterior; si no se desocupa, él mismo contesta `TerminalOcupada`.
        withTimeoutOrNull(ESPERA_DEL_MOTOR_MS) { motor.ocupacion.first { it == Ocupacion.LIBRE } }
        // El número de operación que guardó Avoqado: con él se devuelve la venta que el banco aprobó sin que esta terminal lo oyera.
        val operacion = pedido.originalOperationNumber.toLong().takeIf { it > 0 }
        enElMotor = fabrica(motor) to SolicitudDeCancelacion(folio, pedido.venueId, venta, caja, operacion)
        return NO_SE_HIZO.takeIf { cortada }
    }

    private companion object {
        const val ESPERA_DEL_MOTOR_MS = 15_000L
        val NO_SE_PUDO_PREPARAR = FinalDeLaDevolucion.No(TextosDeLaDevolucion.NO_SE_PUDO_PREPARAR, reintentar = true)
        val NO_SE_HIZO = FinalDeLaDevolucion.No(TextosDeLaDevolucion.NO_SE_HIZO, reintentar = true)
    }
}
