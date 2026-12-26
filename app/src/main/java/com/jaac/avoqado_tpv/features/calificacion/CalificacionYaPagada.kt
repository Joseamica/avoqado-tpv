package com.jaac.avoqado_tpv.features.calificacion

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.Response
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** La calificación del cliente sobre UN ticket ya pagado. */
data class Calificacion(
    /** La llave del ticket. */
    val ticket: String,
    /** El SERVIDOR confirmó que este ticket se puede calificar. */
    val sePregunta: Boolean = false,
    val motivos: List<String> = emptyList(),
    /** El ticket digital también trae estrellas (Pro). */
    val enElTicket: Boolean = false,
    val ligaDeGoogle: String? = null,
    val estrellas: Int = 0,
    /** Ya salió: no se cambia. */
    val enviada: Boolean = false,
) {
    val pideMotivo get() = estrellas in 1..3 && !enviada
    val aGoogle get() = ligaDeGoogle?.takeIf { estrellas == 5 }
}

/**
 * Dueño único de la calificación ya pagado (founder, 25-dic-2026: docs/audit/2026-12-25-preguntas-de-calificacion). Vive en la app, no en
 * la pantalla: el aviso de la impresora la quita y la regresa, y «Nueva Orden» no espera a nadie. Un ticket, un envío. Si no hay red, la
 * calificación se pierde (el cliente la puede dar desde su ticket): nunca frena, repite ni toca un cobro.
 */
@Singleton
class CalificacionYaPagada @VisibleForTesting internal constructor(
    private val api: CalificacionApi,
    private val alcance: CoroutineScope,
) {
    @Inject constructor(api: CalificacionApi) : this(api, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))

    private val _estado = MutableStateFlow<Calificacion?>(null)
    val estado: StateFlow<Calificacion?> = _estado.asStateFlow()
    private var sinMotivo: Job? = null

    /** Un cobro terminó con este ticket. Lo que el cliente anterior dejó sin motivo sale ahora. */
    fun preguntar(ticket: String) {
        if (_estado.value?.ticket == ticket) return
        motivo(null)
        _estado.value = Calificacion(ticket)
        alcance.launch {
            val datos = intentar(2) { api.estado(ticket) }?.body()?.data?.takeIf { it.canSubmit == true } ?: return@launch
            _estado.update { actual ->
                if (actual?.ticket != ticket) actual
                else actual.copy(
                    sePregunta = true,
                    motivos = datos.reasons?.takeIf { it.isNotEmpty() } ?: MOTIVOS_DE_FABRICA,
                    enElTicket = datos.reviewsEnabled == true,
                    ligaDeGoogle = datos.googleReviewUrl,
                )
            }
        }
    }

    /** Con 4 y 5 sale en el acto; con 1 a 3 espera el motivo, a lo más [ESPERA_DEL_MOTIVO_MS]. Mientras no sale, se puede corregir. */
    fun calificar(estrellas: Int) {
        val actual = _estado.value?.takeIf { it.sePregunta && !it.enviada } ?: return
        sinMotivo?.cancel()
        _estado.value = actual.copy(estrellas = estrellas)
        if (estrellas > 3) mandar(null) else sinMotivo = alcance.launch { delay(ESPERA_DEL_MOTIVO_MS); mandar(null) }
    }

    fun motivo(motivo: String?) {
        if (_estado.value?.pideMotivo != true) return
        sinMotivo?.cancel()
        mandar(motivo)
    }

    private fun mandar(motivo: String?) {
        val c = _estado.value ?: return
        _estado.value = c.copy(enviada = true)
        alcance.launch { intentar(3) { api.calificar(c.ticket, NotaDelCliente(c.estrellas, motivo)) } }
    }

    /** La red y el 5xx se reintentan; cualquier otra respuesta es final (400 = ese ticket ya estaba calificado). */
    private suspend fun <T> intentar(veces: Int, pedir: suspend () -> Response<T>): Response<T>? {
        repeat(veces) { i ->
            if (i > 0) delay(2_000L * i)
            try {
                pedir().let { if (it.code() < 500) return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w("⭐ [Calificación] intento ${i + 1} de $veces: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    private companion object {
        const val ESPERA_DEL_MOTIVO_MS = 20_000L
        val MOTIVOS_DE_FABRICA = listOf("Tiempo de espera", "Atención", "Otro")
    }
}

/**
 * La llave del ticket que se le pregunta al cliente, o `null`. [noAplica] = reembolso, venta serializada, kiosco, en cola o sin registrar.
 * [calificadaEnElPos] = un POS anterior ya la preguntó. `skipReview` sin su gemelo del POS = cobro de prueba o venta serializada.
 */
fun ticketPorCalificar(
    recibo: PaymentReceipt?,
    noAplica: Boolean = false,
    calificadaEnElPos: Int? = null,
    skipReview: Boolean = false,
    externalSkipReview: Boolean = false,
): String? = recibo?.accessKey?.takeIf { it.isNotBlank() && !noAplica && calificadaEnElPos == null && (!skipReview || externalSkipReview) }

/** La puerta de las pantallas de cobro a [CalificacionYaPagada], con el interruptor «Pedir calificación» del aparato. */
@HiltViewModel
class CalificacionViewModel @Inject constructor(
    private val calificacion: CalificacionYaPagada,
    private val ajustes: TpvSettingsRepository,
) : ViewModel() {
    val estado = calificacion.estado
    fun preguntar(ticket: String) { if (ajustes.getCurrentSettings().showReviewScreen) calificacion.preguntar(ticket) }
    fun calificar(estrellas: Int) = calificacion.calificar(estrellas)
    fun motivo(motivo: String) = calificacion.motivo(motivo)
}
