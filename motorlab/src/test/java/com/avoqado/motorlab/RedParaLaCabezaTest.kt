package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.Red
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** La red de la cabeza: sólo afirma lo que Android contestó, y dice cuando no contesta. */
class RedParaLaCabezaTest {
    private var reloj = 0L

    private fun cabeza(hayRed: () -> Boolean) = RedParaLaCabeza(object : Red { override fun hayRed() = hayRed() }) { reloj }

    @Test fun `si preguntar lanza lo dice, sin el mensaje, y la siguiente que contesta lo quita`() {
        var falla = true
        val red = cabeza { if (falla) throw SecurityException("no se enseña") else true }
        assertEquals("sin leer", red.texto())
        red.preguntar()
        assertEquals("ilegible (SecurityException)", red.texto())
        falla = false
        red.preguntar()
        assertEquals("sí", red.texto())
    }

    @Test fun `una pregunta que no regresa se dice pasados los 3 s, y al contestar se quita`() {
        val dentro = Semaphore(0)
        val contesta = Semaphore(0)
        var cuelga = false
        val red = cabeza {
            if (cuelga) {
                dentro.release()
                contesta.acquire()
            }
            !cuelga
        }
        red.preguntar()
        cuelga = true
        reloj = 10_000
        val pregunta = thread(isDaemon = true) { red.preguntar() }
        assertTrue(dentro.tryAcquire(5, TimeUnit.SECONDS))
        reloj = 13_000
        assertEquals("sí", red.texto())
        reloj = 13_001
        assertEquals("ilegible (SinRespuesta)", red.texto())
        contesta.release()
        pregunta.join(5_000)
        assertEquals("no", red.texto())
    }
}
