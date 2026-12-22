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
import com.pax.jemv.clcommon.RetCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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
import java.util.Collections
import java.util.UUID

/**
 * Bloque 2 · T14 (N1, P3): el motor ya no le pone reloj a la lectura, así que los 30 s de la antena los cuida el lector. Y P7 bis: de
 * quién es la tarjeta que ya está en la ranura. El motor y el [LectorPax] de verdad, con la PAX de mentira, el MISMO reloj falso y el
 * Blumon simulado por HTTPS.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MotorConLectorPaxTest {

    @Test(timeout = 60_000) fun `n1a antena que acaba justo antes de sus 30 s sale una vez`() {
        val (final, ventas) = antena(acabaEnMs = 29_999)
        assertTrue("$final", final is EventoDeCobro.Aprobado)
        assertEquals(1, ventas)
    }

    @Test(timeout = 60_000) fun `n1b antena que acaba justo despues de sus 30 s no sale`() {
        val (final, ventas) = antena(acabaEnMs = 30_001)
        assertEquals(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.LECTURA_VENCIDA, null), final)
        assertEquals(0, ventas)
    }

    // ───────────── Con el chip abierto: de quién es la tarjeta que está en la ranura (P7 bis) ─────────────

    /** La mete mientras la cajera teclea el importe. */
    @Test(timeout = 60_000) fun `la tarjeta que entra antes de tocar Cobrar es de esta venta`() = seLeePorChip { ranura = { true } }

    /** Inyecta la ranura: ocupada en cuanto Blumon recibe la primera petición de la sesión. */
    @Test(timeout = 60_000) fun `la tarjeta que entra mientras se conecta es de esta venta`() =
        seLeePorChip { blumon -> ranura = { blumon.simulador.pedidas(BlumonSimuladoDispatcher.TOKEN).isNotEmpty() } }

    /** Aquí nadie alistó el lector: no se sabe si la de adentro es de un cliente anterior. */
    @Test(timeout = 60_000) fun `la que ya estaba al tocar Cobrar sigue siendo la olvidada`() {
        val c = cobrar(chip = true) { ranura = { true } }
        assertTrue("${c.final}", c.final is EventoDeCobro.Aprobado)
        assertTrue("${c.llamadas}", "chip:leerChip" !in c.llamadas && "chip:prepararContacto $IMPORTE" !in c.llamadas)
        assertEquals("sólo por la antena", 1, c.llamadas.count { it == "kernel" })
        assertTrue("${c.avisos}", c.avisos.any { it is AvisoDelLector.RetiraLaAnterior })
        assertEquals(1, c.ventas)
    }

    /** La primera vez el chip no contesta; sacan la tarjeta, la vuelven a meter y se queda adentro. */
    @Test(timeout = 60_000) fun `un chip que no contesta y luego si sale una sola vez al banco`() {
        val c = cobrar(chip = true) {
            var lecturas = 0
            var adentro = 0
            val contesta = lecturaDelChip
            ranura = { adentro-- > 0 }
            ambos = { adentro = if (lecturas == 0) 1 else Int.MAX_VALUE; Gano.CHIP }
            lecturaDelChip = { o -> if (lecturas++ == 0) Kernel(null, RetCode.ICC_RESET_ERR, null, null) else contesta(o) }
        }
        assertTrue("${c.final}", c.final is EventoDeCobro.Aprobado)
        assertEquals(2, c.llamadas.count { it == "chip:leerChip" })
        assertTrue("${c.avisos}", c.avisos.any { it is AvisoDelLector.MeteOtraVez })
        assertEquals(1, c.ventas)
    }

    /** A meses, sólo por chip: la olvidada ya no se cobra por la antena, y la que entró con la ranura ya vista vacía sale una vez al banco. */
    @Test(timeout = 60_000) fun `msi19 a meses la olvidada no cobra y la que entro despues de ver vacia la ranura si`() {
        val olvidada = cobrar(chip = true, meses = 3) { ranura = { true } }
        assertEquals(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.TERMINAL_OCUPADA, null), olvidada.final)
        assertEquals(0, olvidada.ventas)
        assertTrue("${olvidada.avisos}", olvidada.avisos.any { it is AvisoDelLector.RetiraLaAnterior })

        val nueva = cobrar(chip = true, alistado = true, meses = 3) { ranura = { true } }
        assertTrue("${nueva.final}", nueva.final is EventoDeCobro.Aprobado)
        assertEquals(1, nueva.ventas)
        assertEquals("${nueva.llamadas}", 1, nueva.llamadas.count { it == "chip:leerChip" })
    }

    /** El lector se alistó con la ranura vacía: la tarjeta que entra después, como dice [arma], sale una vez al banco y por chip. */
    private fun seLeePorChip(arma: PaxDeMentira.(BlumonDePrueba) -> Unit) {
        val c = cobrar(chip = true, alistado = true, arma = arma)
        assertTrue("${c.final}", c.final is EventoDeCobro.Aprobado)
        assertEquals("${c.llamadas}", 1, c.llamadas.count { it == "chip:leerChip" })
        assertTrue("${c.avisos}", c.avisos.none { it is AvisoDelLector.RetiraLaAnterior })
        assertEquals(1, c.ventas)
    }

    /** Una venta sin chip cuya lectura por la antena termina a los [acabaEnMs]: el reloj se adelanta dentro del kernel. */
    private fun antena(acabaEnMs: Long): Pair<EventoDeCobro, Int> {
        val reloj = RelojFalso()
        return cobrar(reloj = reloj) { alLeer = { reloj.adelantar(acabaEnMs) } }.let { it.final to it.ventas }
    }

    /** Cómo terminó una venta, cuántas llegaron al banco, las llamadas a la PAX y los avisos que vio el cliente. */
    private class Corrida(val final: EventoDeCobro, val ventas: Int, val llamadas: List<String>, val avisos: List<AvisoDelLector>)

    /** Una venta de $25.00 con el motor y el lector de verdad; [arma] le pone el guion a la PAX, ya [alistado] el lector. */
    private fun cobrar(
        chip: Boolean = false, alistado: Boolean = false, reloj: RelojFalso = RelojFalso(), meses: Int? = null,
        arma: PaxDeMentira.(BlumonDePrueba) -> Unit,
    ): Corrida = runBlocking {
        val red = object : Red { override fun hayRed() = true }
        val pax = PaxDeMentira().apply {
            tags = VISA + (0x9F02 to hex("000000002500"))
            tagsDelChip = MASTERCARD_CON_NIP + (0x9F02 to hex("000000002500"))
            codigoDeContacto = 0
        }
        val fondo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val libreta = Libreta.abrir(RuntimeEnvironment.getApplication(), "motor-con-lector-${UUID.randomUUID()}.db") { _, _ -> }
        BlumonDePrueba().use { blumon ->
            val lector = LectorPax(pax, red, ahoraMs = reloj::ahora)
            if (alistado) {
                lector.alistar()
                check(lector.sinVueltasPendientes())
            }
            pax.arma(blumon)
            val avisos = Collections.synchronizedList(mutableListOf<AvisoDelLector>())
            val viendo = launch(Dispatchers.Unconfined) { lector.aviso.collect { avisos += it } }
            try {
                val motor = crearMotorDeCobroParaPruebas(
                    lector, red, libreta, blumon.url, "http://127.0.0.1:1/", reloj::ahora, { Instant.EPOCH }, fondo, abrirChipMastercard = chip,
                )
                motor.recuperar()
                val s = SolicitudDeVenta(AttemptId.nuevo(), "venue-de-prueba", IMPORTE, Origen.LOCAL_SIN_SOLICITUD, reloj.ahora(), meses = meses)
                val final = motor.cobrar(s, Toque(s.id, s.tocadoEn)).toList().last()
                val ventas = blumon.simulador.pedidas(BlumonSimuladoDispatcher.VENTA).size
                Corrida(final, ventas, pax.pasosConChip(), synchronized(avisos) { avisos.toList() })
            } finally {
                pax.ranura = { false } // el vigilante del aviso se apaga solo
                viendo.cancel()
                fondo.cancel()
            }
        }
    }

    private companion object {
        const val IMPORTE = 2_500L // $.50 es un silencio en `EscenarioDeBlumon`
    }
}
