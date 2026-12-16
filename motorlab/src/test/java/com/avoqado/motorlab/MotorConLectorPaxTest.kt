package com.avoqado.motorlab

import android.app.Application
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.motor.BlumonDePrueba
import com.avoqado.cobropropio.motor.crearMotorDeCobroParaPruebas
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.time.Instant

/**
 * Bloque 2 · T14 (N1, P3): el motor ya no le pone reloj a la lectura, así que los 30 s de la antena los cuida el lector. El motor y el
 * [LectorPax] de verdad, con la PAX de mentira, el MISMO reloj falso y el Blumon simulado por HTTPS.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MotorConLectorPaxTest {

    @Test(timeout = 60_000) fun `n1a antena que acaba justo antes de sus 30 s sale una vez`() {
        val (final, ventas) = cobrar(acabaEnMs = 29_999)
        assertTrue("$final", final is EventoDeCobro.Aprobado)
        assertEquals(1, ventas)
    }

    @Test(timeout = 60_000) fun `n1b antena que acaba justo despues de sus 30 s no sale`() {
        val (final, ventas) = cobrar(acabaEnMs = 30_001)
        assertEquals(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.LECTURA_VENCIDA, null), final)
        assertEquals(0, ventas)
    }

    /** Una venta de $25.00 cuya lectura por la antena termina a los [acabaEnMs]: el reloj se adelanta dentro del kernel. */
    private fun cobrar(acabaEnMs: Long): Pair<EventoDeCobro, Int> = runBlocking {
        val reloj = RelojFalso()
        val red = object : Red { override fun hayRed() = true }
        val pax = PaxDeMentira().apply {
            alLeer = { reloj.adelantar(acabaEnMs) }
            tags = VISA + (0x9F02 to hex("000000002500"))
        }
        val fondo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val libreta = Libreta.abrir(RuntimeEnvironment.getApplication(), "motor-con-lector-$acabaEnMs.db") { _, _ -> }
        BlumonDePrueba().use { blumon ->
            try {
                val motor = crearMotorDeCobroParaPruebas(
                    LectorPax(pax, red, ahoraMs = reloj::ahora), red, libreta, blumon.url, "http://127.0.0.1:1/",
                    reloj::ahora, { Instant.EPOCH }, fondo,
                )
                motor.recuperar()
                val s = SolicitudDeVenta(AttemptId.nuevo(), "venue-de-prueba", IMPORTE, Origen.LOCAL_SIN_SOLICITUD, reloj.ahora())
                val final = motor.cobrar(s, Toque(s.id, s.tocadoEn)).toList().last()
                final to blumon.simulador.pedidas(BlumonSimuladoDispatcher.VENTA).size
            } finally {
                fondo.cancel()
            }
        }
    }

    private companion object {
        const val IMPORTE = 2_500L // $.50 es un silencio en `EscenarioDeBlumon`
    }
}
