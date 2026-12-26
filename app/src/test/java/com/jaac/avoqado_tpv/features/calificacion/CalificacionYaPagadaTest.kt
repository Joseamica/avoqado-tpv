package com.jaac.avoqado_tpv.features.calificacion

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/** Una calificación por ticket, ya pagado (founder, 25-dic-2026). Nada de esto puede frenar ni repetir un cobro. */
@OptIn(ExperimentalCoroutinesApi::class)
class CalificacionYaPagadaTest {

    private class Servidor : CalificacionApi {
        val google = "https://search.google.com/local/writereview?placeid=ChIJ12345abc"
        var estados: (String) -> Response<EstadoDeCalificacion> = { Response.success(se(true)) }
        var respuestas: () -> Response<okhttp3.ResponseBody> = { Response.success("{}".toResponseBody()) }
        var tarda: (String) -> Long = { 0 }
        var preguntas = 0
        val mandadas = mutableListOf<Pair<String, NotaDelCliente>>()

        fun se(puede: Boolean) = EstadoDeCalificacion(
            EstadoDeCalificacion.Datos(canSubmit = puede, reviewsEnabled = true, googleReviewUrl = google, reasons = listOf("Tiempo de espera", "Comida", "Otro")),
        )

        override suspend fun estado(ticket: String): Response<EstadoDeCalificacion> {
            preguntas++
            delay(tarda(ticket))
            return estados(ticket)
        }

        override suspend fun calificar(ticket: String, nota: NotaDelCliente): Response<okhttp3.ResponseBody> {
            mandadas += ticket to nota
            return respuestas()
        }
    }

    private val servidor = Servidor()
    private fun TestScope.nueva() = CalificacionYaPagada(servidor, this)
    private fun error(codigo: Int) = Response.error<okhttp3.ResponseBody>(codigo, "".toResponseBody())

    @Test
    fun `pregunta solo cuando el servidor confirma que ese ticket se puede calificar`() = runTest {
        val c = nueva()
        c.preguntar("t1")
        assertThat(c.estado.value!!.sePregunta).isFalse()
        advanceUntilIdle()
        assertThat(c.estado.value!!.sePregunta).isTrue()
        assertThat(c.estado.value!!.motivos).containsExactly("Tiempo de espera", "Comida", "Otro").inOrder()

        servidor.estados = { Response.success(servidor.se(false)) }
        c.preguntar("t2")
        advanceUntilIdle()
        assertThat(c.estado.value!!.sePregunta).isFalse()
    }

    @Test
    fun `con 5 se manda una sola vez, como hecha en la terminal`() = runTest {
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        c.calificar(5); c.calificar(1); advanceUntilIdle()
        assertThat(servidor.mandadas).containsExactly("t1" to NotaDelCliente(5, null))
        assertThat(servidor.mandadas.single().second.fromDevice).isTrue()
        assertThat(c.estado.value!!.aGoogle).isEqualTo(servidor.google)
    }

    @Test
    fun `con 2 espera el motivo y manda uno solo`() = runTest {
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        c.calificar(2); runCurrent()
        assertThat(servidor.mandadas).isEmpty()
        assertThat(c.estado.value!!.pideMotivo).isTrue()
        c.motivo("Comida"); c.motivo("Otro"); advanceUntilIdle()
        assertThat(servidor.mandadas).containsExactly("t1" to NotaDelCliente(2, "Comida"))
        assertThat(c.estado.value!!.pideMotivo).isFalse()
        assertThat(c.estado.value!!.aGoogle).isNull()
    }

    @Test
    fun `si nadie toca el motivo, a los 20 segundos se manda sin el`() = runTest {
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        c.calificar(1); advanceTimeBy(19_000); runCurrent()
        assertThat(servidor.mandadas).isEmpty()
        advanceUntilIdle()
        assertThat(servidor.mandadas).containsExactly("t1" to NotaDelCliente(1, null))
    }

    @Test
    fun `antes de mandarse se puede corregir la estrella, y sale una sola`() = runTest {
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        c.calificar(1); runCurrent(); c.calificar(5); advanceUntilIdle()
        assertThat(servidor.mandadas).containsExactly("t1" to NotaDelCliente(5, null))
    }

    @Test
    fun `al empezar otro ticket lo elegido sale con la llave del suyo y el nuevo empieza vacio`() = runTest {
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        c.calificar(3); runCurrent()
        c.preguntar("t2"); advanceUntilIdle()
        assertThat(servidor.mandadas).containsExactly("t1" to NotaDelCliente(3, null))
        assertThat(c.estado.value!!.ticket).isEqualTo("t2")
        assertThat(c.estado.value!!.estrellas).isEqualTo(0)
    }

    @Test
    fun `si la pantalla se quita y vuelve, el mismo ticket sigue donde iba`() = runTest {
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        c.calificar(2); runCurrent()
        c.preguntar("t1"); runCurrent()
        assertThat(c.estado.value!!.estrellas).isEqualTo(2)
        assertThat(servidor.preguntas).isEqualTo(1)
        c.motivo("Otro"); advanceUntilIdle()
        assertThat(servidor.mandadas).hasSize(1)
    }

    @Test
    fun `la respuesta tardia de un ticket no enciende la pregunta de otro`() = runTest {
        servidor.tarda = { if (it == "t1") 5_000 else 0 }
        servidor.estados = { Response.success(servidor.se(it == "t1")) }
        val c = nueva()
        c.preguntar("t1"); runCurrent(); c.preguntar("t2"); advanceUntilIdle()
        assertThat(c.estado.value!!.ticket).isEqualTo("t2")
        assertThat(c.estado.value!!.sePregunta).isFalse()
    }

    @Test
    fun `sin red no se pregunta, y tras dos intentos se deja`() = runTest {
        servidor.estados = { throw IOException("sin red") }
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        assertThat(c.estado.value!!.sePregunta).isFalse()
        assertThat(servidor.preguntas).isEqualTo(2)
    }

    @Test
    fun `al mandar, la red y el 5xx se reintentan hasta 3 veces y el 4xx es final`() = runTest {
        val c = nueva()
        val turnos = ArrayDeque(listOf<() -> Response<okhttp3.ResponseBody>>({ throw IOException() }, { error(503) }, { throw IOException() }, { error(400) }))
        servidor.respuestas = { turnos.removeFirst()() }
        c.preguntar("t1"); advanceUntilIdle(); c.calificar(5); advanceUntilIdle()
        assertThat(servidor.mandadas).hasSize(3)
        c.preguntar("t2"); advanceUntilIdle(); c.calificar(5); advanceUntilIdle()
        assertThat(servidor.mandadas).hasSize(4)
    }

    @Test
    fun `un servidor anterior no manda motivos ni google - salen los de fabrica`() = runTest {
        servidor.estados = { Response.success(EstadoDeCalificacion(EstadoDeCalificacion.Datos(canSubmit = true))) }
        val c = nueva()
        c.preguntar("t1"); advanceUntilIdle()
        assertThat(c.estado.value!!.motivos).isNotEmpty()
        c.calificar(5)
        assertThat(c.estado.value!!.aGoogle).isNull()
    }

    @Test
    fun `que cobros se pueden calificar`() {
        val recibo = PaymentReceipt(paymentId = "p1", receiptUrl = "https://x/receipt/t1", accessKey = "t1", amount = BigDecimal.TEN, tipAmount = BigDecimal.ZERO)
        assertThat(ticketPorCalificar(recibo)).isEqualTo("t1")
        assertThat(ticketPorCalificar(null)).isNull()
        assertThat(ticketPorCalificar(recibo.copy(accessKey = ""))).isNull()
        assertThat(ticketPorCalificar(recibo, noAplica = true)).isNull()
        // El POS viejo ya la preguntó y la mandó con el cobro.
        assertThat(ticketPorCalificar(recibo, calificadaEnElPos = 4)).isNull()
        // Cobro de prueba o venta serializada: `skipReview` de la terminal. El que manda el POS trae siempre los dos y sí se pregunta.
        assertThat(ticketPorCalificar(recibo, skipReview = true, externalSkipReview = false)).isNull()
        assertThat(ticketPorCalificar(recibo, skipReview = true, externalSkipReview = true)).isEqualTo("t1")
    }
}
