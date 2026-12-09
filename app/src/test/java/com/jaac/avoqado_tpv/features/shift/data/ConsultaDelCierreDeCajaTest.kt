package com.jaac.avoqado_tpv.features.shift.data

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.remotepayment.BandejaServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery.LecturaDelIntento
import com.jaac.avoqado_tpv.features.shift.data.repository.ConsultaDelCierreDeCaja
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation
import com.jaac.avoqado_tpv.features.shift.domain.textoDelCierreBloqueado
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * D3 («ninguna duda de cobro sin salida», QA 2-nov): lo que hace el cierre de Caja al preguntar antes de rechazarse. Sin Room: aquí
 * se prueba el tope con el reloj virtual, que con los hilos de Room vencería antes de tiempo (el recorrido con Room de verdad va en
 * `LiberacionPorSolicitudRoomTest`).
 */
class ConsultaDelCierreDeCajaTest {
    private val recuperacion = mockk<LedgerServerRecovery>()
    private val bandeja = mockk<BandejaServerRecovery>()
    private val socket = mockk<SocketManager>(relaxed = true)
    private val consulta = ConsultaDelCierreDeCaja(recuperacion, bandeja, dagger.Lazy { socket })

    init {
        coEvery { recuperacion.liberarDudasLocales("v1", any()) } returns LedgerServerRecovery.Solas()
    }

    private fun intento(id: String) = LocalShiftObligation("ATTEMPT", id, 1, "MANAGED", "s1")
    private fun remota(id: String) = LocalShiftObligation("REMOTE", id, 1, "MANAGED", "s1")

    @Test fun `pregunta como Consultar - sin gastar el turno - y con respuesta no es falta de conexion`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null, servidorContesto = true)

        assertThat(consulta.preguntar("v1", listOf(intento("a1")))).isFalse()

        coVerify(exactly = 1) { recuperacion.recoverOne("v1", "a1", any(), false) }
    }

    @Test fun `un resultado que la bandeja resolvio al preguntar se le emite al servidor`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento("""{"status":"success"}""", servidorContesto = true)

        consulta.preguntar("v1", listOf(intento("a1")))

        verify(exactly = 1) { socket.emitDurableTerminalPaymentResult("""{"status":"success"}""") }
    }

    @Test fun `sin respuesta de nadie es falta de conexion`() = runTest {
        coEvery { recuperacion.recoverOne("v1", any(), any(), false) } returns LecturaDelIntento(null, sinRespuesta = true)

        assertThat(consulta.preguntar("v1", listOf(intento("a1"), intento("a2")))).isTrue()

        coVerify(exactly = 1) { recuperacion.recoverOne("v1", "a2", any(), false) } // una sin respuesta no deja sin turno a las demás
    }

    /**
     * 9e r2 (Codex #5): si CUALQUIER consulta falló, el mensaje pide revisar el internet aunque otra haya salido bien. Una duda que
     * Avoqado resolvió más la aprobada cuya consulta falló: la aprobada no se va a registrar sola mientras no haya conexión.
     */
    @Test fun `una consulta que fallo pide revisar el internet aunque otra haya salido bien`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "enDuda", any(), false) } returns LecturaDelIntento(null, servidorContesto = true)
        coEvery { recuperacion.recoverOne("v1", "aprobada", any(), false) } returns LecturaDelIntento(null, sinRespuesta = true)

        assertThat(consulta.preguntar("v1", listOf(intento("enDuda"), intento("aprobada")))).isTrue()
    }

    @Test fun `lo que no habia que preguntar no es falta de conexion`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null)

        assertThat(consulta.preguntar("v1", listOf(intento("a1")))).isFalse()
    }

    @Test fun `el tope corta la consulta aunque el servidor no conteste nunca`() = runTest {
        coEvery { recuperacion.recoverOne("v1", any(), any(), false) } coAnswers {
            delay(60_000)
            LecturaDelIntento(null, servidorContesto = true)
        }
        val inicio = currentTime

        val sinRespuesta = consulta.preguntar("v1", listOf(intento("a1"), intento("a2")))

        assertThat(currentTime - inicio).isEqualTo(ConsultaDelCierreDeCaja.TOPE_MS)
        assertThat(sinRespuesta).isTrue()
        coVerify(exactly = 0) { recuperacion.recoverOne("v1", "a2", any(), false) }
    }

    /**
     * 9e r3 (Codex #2): el corte de la Caja a los 5 s también es «sin respuesta». Una duda resuelta y luego la consulta de la
     * aprobada colgada hasta el corte: el mensaje pide revisar el internet, no «se registra solo».
     */
    @Test fun `el corte de 5 s tras una duda resuelta pide revisar el internet`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "enDuda", any(), false) } returns LecturaDelIntento(null, servidorContesto = true)
        coEvery { recuperacion.recoverOne("v1", "aprobada", any(), false) } coAnswers { delay(60_000); LecturaDelIntento(null) }
        val inicio = currentTime

        assertThat(consulta.preguntar("v1", listOf(intento("enDuda"), intento("aprobada")))).isTrue()
        assertThat(currentTime - inicio).isEqualTo(ConsultaDelCierreDeCaja.TOPE_MS)
    }

    @Test fun `una remota se concilia por la bandeja y un intento nunca`() = runTest {
        coEvery { bandeja.conciliar("v1", any()) } returns BandejaServerRecovery.Resultado(consultadas = 1, conciliadas = 0, sinRespuesta = 0)

        assertThat(consulta.preguntar("v1", listOf(remota("r1")))).isFalse()

        coVerify(exactly = 1) { bandeja.conciliar("v1", any()) }
        coVerify(exactly = 0) { recuperacion.recoverOne(any(), any(), any(), any()) }
    }

    @Test fun `una remota sin respuesta es falta de conexion`() = runTest {
        coEvery { bandeja.conciliar("v1", any()) } returns BandejaServerRecovery.Resultado(consultadas = 0, conciliadas = 0, sinRespuesta = 1)

        assertThat(consulta.preguntar("v1", listOf(remota("r1")))).isTrue()
    }

    @Test fun `M-2 si S6 contesto pero la solicitud se quedo sin respuesta es falta de conexion`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null, servidorContesto = true, sinRespuesta = true)

        assertThat(consulta.preguntar("v1", listOf(intento("a1")))).isTrue()
    }

    @Test fun `M-2 una remota con un error del servidor es falta de conexion`() = runTest {
        coEvery { bandeja.conciliar("v1", any()) } returns BandejaServerRecovery.Resultado(consultadas = 0, conciliadas = 0, sinRespuesta = 0, conErrorDelServidor = 1)

        assertThat(consulta.preguntar("v1", listOf(remota("r1")))).isTrue()
    }

    @Test fun `M-5 con un intento en duda tambien pide la liberacion de las dudas locales`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null, servidorContesto = true)

        consulta.preguntar("v1", listOf(intento("a1")))

        coVerify(exactly = 1) { recuperacion.liberarDudasLocales("v1", any()) }
    }

    @Test fun `M-5 sin intentos no la pide`() = runTest {
        coEvery { bandeja.conciliar("v1", any()) } returns BandejaServerRecovery.Resultado(consultadas = 1, conciliadas = 0, sinRespuesta = 0)

        consulta.preguntar("v1", listOf(remota("r1")))

        coVerify(exactly = 0) { recuperacion.liberarDudasLocales(any(), any()) }
    }

    @Test fun `M-5 si esa peticion se queda sin respuesta es falta de conexion`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null)
        coEvery { recuperacion.liberarDudasLocales("v1", any()) } returns LedgerServerRecovery.Solas(sinRespuesta = 1)

        assertThat(consulta.preguntar("v1", listOf(intento("a1")))).isTrue()
    }

    /** 9e r2 (Codex #5): una duda liberada no tapa la consulta que falló. */
    @Test fun `M-5 una duda liberada no tapa la consulta que fallo`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null, sinRespuesta = true)
        coEvery { recuperacion.liberarDudasLocales("v1", any()) } returns LedgerServerRecovery.Solas(liberadas = 1)

        assertThat(consulta.preguntar("v1", listOf(intento("a1")))).isTrue()
    }

    @Test fun `M-5 va dentro del mismo tope de la consulta`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null)
        coEvery { recuperacion.liberarDudasLocales("v1", any()) } coAnswers {
            delay(60_000)
            LedgerServerRecovery.Solas()
        }
        val inicio = currentTime

        val sinRespuesta = consulta.preguntar("v1", listOf(intento("a1")))

        assertThat(currentTime - inicio).isEqualTo(ConsultaDelCierreDeCaja.TOPE_MS)
        assertThat(sinRespuesta).isTrue()
    }

    @Test fun `sin remotas no se toca la bandeja`() = runTest {
        coEvery { recuperacion.recoverOne("v1", "a1", any(), false) } returns LecturaDelIntento(null, servidorContesto = true)

        consulta.preguntar("v1", listOf(intento("a1")))

        coVerify(exactly = 0) { bandeja.conciliar(any(), any()) }
    }

    // ── El mensaje: qué falta y qué hacer ───────────────────────────────────────────────────────────────────────────────────

    @Test fun `el mensaje cuenta lo que falta, en singular y en plural`() {
        for ((operaciones, delPos, esperado) in listOf(
            Triple(1, 0, "1 operación con tarjeta sin confirmar"),
            Triple(3, 0, "3 operaciones con tarjeta sin confirmar"),
            Triple(0, 1, "1 operación del POS sin terminar"),
            Triple(0, 2, "2 operaciones del POS sin terminar"),
            Triple(1, 2, "1 operación con tarjeta sin confirmar y 2 operaciones del POS sin terminar"),
        )) {
            assertThat(textoDelCierreBloqueado(operaciones, delPos, sinRespuesta = false)).contains(esperado)
            assertThat(textoDelCierreBloqueado(operaciones, delPos, sinRespuesta = true)).contains(esperado)
        }
    }

    /** Todas las combinaciones que pueden bloquear un cierre, con y sin respuesta de Avoqado. */
    private fun cadaMensaje(prueba: (total: Int, texto: String) -> Unit) {
        for (operaciones in 0..3) for (delPos in 0..3) for (sinRespuesta in listOf(false, true)) {
            if (operaciones + delPos > 0) prueba(operaciones + delPos, textoDelCierreBloqueado(operaciones, delPos, sinRespuesta))
        }
    }

    @Test fun `M-1 el mensaje no dice cobro ni venta, porque lo que esta en duda puede ser una devolucion`() = cadaMensaje { _, texto ->
        assertThat(texto.lowercase()).doesNotContain("cobr")
        assertThat(texto.lowercase()).doesNotContain("venta")
    }

    @Test fun `M-1 con una sola habla en singular y con varias en plural`() = cadaMensaje { total, texto ->
        if (total == 1) {
            assertThat(texto).contains("No la repitas")
            assertThat(texto).doesNotContain("Las que")
            assertThat(texto).doesNotContain("siguen")
        } else {
            assertThat(texto).contains("No las repitas")
            assertThat(texto).doesNotContain("Si vino")
            assertThat(texto).doesNotContain("sigue igual")
        }
    }

    @Test fun `sin respuesta el mensaje pide internet, con respuesta dice donde se resuelve`() {
        val sinRed = textoDelCierreBloqueado(1, 0, sinRespuesta = true)
        assertThat(sinRed).contains("Sin conexión")
        assertThat(sinRed).contains("internet")

        val conRed = textoDelCierreBloqueado(1, 0, sinRespuesta = false)
        assertThat(conRed).doesNotContain("Sin conexión")
        assertThat(conRed).contains("POS")
        assertThat(conRed).contains("soporte")
    }

    /** D20: lo que el aviso verde ya no nombra se resuelve en Pagos › «Por revisar»; soporte queda al final, no como única salida. */
    @Test fun `D20 con respuesta, antes de soporte manda a Pagos - Por revisar`() {
        for ((operaciones, delPos) in listOf(1 to 0, 2 to 0, 1 to 1, 3 to 2)) {
            val texto = textoDelCierreBloqueado(operaciones, delPos, sinRespuesta = false)
            assertThat(texto).contains("Pagos › «Por revisar»")
            assertThat(texto.indexOf("Por revisar")).isLessThan(texto.indexOf("soporte"))
            // Codex r1 #2: lo que bloquea puede no estar en la lista (devolución, aprobado, en curso): no se promete que esté.
            assertThat(texto).containsMatch("Si no aparecen? ahí")
        }
        // Sólo del POS: «Por revisar» no tiene nada suyo que ofrecer.
        assertThat(textoDelCierreBloqueado(0, 2, sinRespuesta = false)).doesNotContain("Por revisar")
    }
}
