package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.LoQueVe
import com.avoqado.cobropropio.libreta.TextoDeLaCajera
import com.avoqado.cobropropio.libreta.textoDeLaCajera
import com.avoqado.cobropropio.motor.LimiteDelFolio
import com.avoqado.cobropropio.red.EnvioObservado
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.REVERSO
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.VENTA
import com.jaac.avoqado_tpv.features.cobropropio.FinalDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.RelojDelCobro
import com.jaac.avoqado_tpv.features.cobropropio.mensajeDelFinal
import com.jaac.avoqado_tpv.features.cobropropio.salidaPorLaFilaDelMotor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Task 6 (§8.1): el caso de Codex y los pasos 8–12 de §4 en secuencia, sobre el banco (motor real, base real de la app, Blumon
 * simulado por HTTPS). «No se cobró» sólo con el reverso salido (`reversoSalio`, medido del lado emisor). Cada pausa detiene un
 * hilo del motor (Room o OkHttp) y sólo la prueba mueve el reloj virtual mientras tanto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
@OptIn(ExperimentalCoroutinesApi::class)
class TmpCasoNuevoTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    /** Una pausa en un hilo del motor, sólo la primera vez: [llego] cuando el hilo entra; sigue cuando la prueba la [abrir]. */
    private class Pausa {
        private val llegada = CountDownLatch(1)
        private val salida = CountDownLatch(1)
        private val usada = AtomicBoolean(false)

        fun detener() {
            if (!usada.compareAndSet(false, true)) return
            llegada.countDown()
            salida.await(T, MILLISECONDS)
        }

        val llego: Boolean get() = llegada.count == 0L

        fun abrir() = salida.countDown()
    }

    /**
     * Task 15: detiene la vuelta 1 ya escrita, con Blumon reteniendo su respuesta. Regresa lo que hay que esperar antes de mover el
     * reloj: Blumon recibió el cuerpo Y el hilo que lo escribió ya salió de `Medidor.despuesDeVaciar`, o sea que está en lectura y su
     * vigía del cuerpo ya no corta. Sin lo segundo, con la máquina cargada el reloj avanzaba entre el `flush` y ese paso (hz:e5be8851:D1).
     */
    private fun detenerAlContestar(b: BancoSobreLaBase, pausa: Pausa): () -> Boolean {
        val emisor = AtomicReference<Thread>()
        b.alVaciar = { terminado, regreso -> if (terminado && regreso) { emisor.set(Thread.currentThread()); Thread.sleep(300) } }
        b.blumon.simulador.antesDeContestarReverso = { pausa.detener() }
        return { pausa.llego && emisor.get()?.stackTrace?.none { it.methodName == "despuesDeVaciar" } == true }
    }

    /** La venta sale y llega a Blumon; regresa su t0 (el reloj no se movió). */
    private fun salida(b: BancoSobreLaBase, s: SolicitudDeVenta) = b.cobrar(s).also {
        b.bombearHasta("la venta llegó a Blumon") { b.blumon.simulador.pedidas(VENTA, s.id).isNotEmpty() }
    }

    /**
     * Lo que decide la pantalla de la app (`salidaPorLaFilaDelMotor`, la tabla de hoy) si su límite de dinero vence en ESTE
     * instante: lee la fila una vez y decide. `NoSePudo(false)` es «No se pudo terminar el cobro.» en `PaymentViewModel`.
     */
    private fun loQueDecideLaApp(b: BancoSobreLaBase, s: SolicitudDeVenta): FinalDelMotor {
        val reloj = RelojDelCobro(Toque(s.id, s.tocadoEn)).apply { tCorte = b.reloj.ahora() - 60_001 }
        return runBlocking {
            salidaPorLaFilaDelMotor(
                b.libreta, reloj, true, b.motor.resolucionesTardias, this, {}, b.reloj::ahora,
                trabajoVivo = { b.motor.trabajaEn(s.id) }, cortar = null, limite = { LimiteDelFolio.DelToque },
            )
        }
    }

    @Test(timeout = T) fun `aprobado, respuesta perdida, compromiso tarde y reverso vetado`() = banco { b ->
        val t0 = b.reloj.ahora()
        // Blumon se calla con la venta: desde la terminal no se distingue de un aprobado con la respuesta perdida.
        val s = b.venta(20)
        val cobro = salida(b, s)
        assertEquals(t0, b.fila(s.id)!!.enviadoEnMs)
        assertEquals("la venta sale con el pendiente puesto", EstadoDelReverso.PENDIENTE, b.fila(s.id)!!.reverso)

        val antesDeAbrir = Pausa()
        val antesDelCommit = Pausa()
        val primerByte = Pausa()
        b.enCompuerta = { cuando, op -> if (op == COMPROMISO && cuando == Compuerta.ANTES_DE_ABRIR) antesDeAbrir.detener() }
        b.antesDelCommit = { if (it == COMPROMISO) antesDelCommit.detener() }

        b.reloj.avanzar(15_000) // sin respuesta a los 15 s: el compromiso se detiene antes de abrir su transacción
        b.bombearHasta("el compromiso llegó a su compuerta") { antesDeAbrir.llego }

        // ── t0+30: el evento, la fila viva y lo que decide la app ──
        b.reloj.avanzar(15_000)
        b.bombearHasta("el cobro soltó a la cajera") { cobro.isCompleted }
        assertEquals(EventoDeCobro.PorConfirmar(s.importeCentavos), cobro.getCompleted().last())
        val a30 = b.fila(s.id)!!
        assertEquals(EstadoDelIntento.ENVIADO, a30.estado)
        assertEquals(EstadoDelReverso.PENDIENTE, a30.reverso)
        assertEquals(LoQueVe(TextoDeLaCajera.AUTORIZANDO, efectivo = false, otraTarjeta = false), textoDeLaCajera(a30, trabajoVivo = true))
        val decide = loQueDecideLaApp(b, s)
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), decide)
        assertEquals("lo que pinta la pantalla (los dos PVM)", "No se pudo terminar el cobro.", mensajeDelFinal(decide))

        // ── el compromiso lee el reloj a t0+39, dentro de su transacción, y su commit sale a t0+42 ──
        b.reloj.avanzar(9_000)
        antesDeAbrir.abrir()
        b.bombearHasta("el compromiso llegó a su commit") { antesDelCommit.llego }
        b.antesDeEscribir = { if (it == 0L) primerByte.detener() }
        b.reloj.avanzar(3_000)
        antesDelCommit.abrir()
        b.bombearHasta("la vuelta 1 va a escribir su primer byte") { primerByte.llego }
        assertEquals(EstadoDelReverso.RECLAMADO, b.fila(s.id)!!.reverso)

        // ── el emisor de la vuelta ya está en t0+45.2: no escribe ni un byte ──
        b.reloj.avanzar(3_200)
        primerByte.abrir()
        b.bombearHasta("la vuelta 1 terminó") { b.reversos.isNotEmpty() }
        b.bombearHasta("el plazo cerró el folio") { b.fila(s.id)!!.estado != EstadoDelIntento.ENVIADO }

        // ── t0+60, tras el veto ──
        b.reloj.avanzar(t0 + 60_000 - b.reloj.ahora())
        b.bombearDurante(MEDIO_SEGUNDO)
        assertEquals(1, b.ventas)
        assertEquals(listOf(EnvioObservado(bytes = 0, cuerpoVaciado = false)), b.reversos)
        assertTrue("ningún reverso llegó a Blumon", b.blumon.simulador.pedidas(REVERSO, s.id).isEmpty())
        val f = b.fila(s.id)!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertFalse(f.reversoSalio)
        assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, efectivo = false, otraTarjeta = true), textoDeLaCajera(f, trabajoVivo = false))
    }

    @Test(timeout = T) fun `una vuelta que sale a +44 termina de escribir antes de +45 y su REVERSADA a +49 se guarda`() = banco { b ->
        val t0 = b.reloj.ahora()
        val s = b.venta(20)
        salida(b, s)
        val commit = Pausa()
        val vaciado = Pausa()
        b.antesDelCommit = { if (it == COMPROMISO) commit.detener() }
        val enLectura = detenerAlContestar(b, vaciado)
        b.reloj.avanzar(15_000)
        b.bombearHasta("el compromiso llegó a su commit") { commit.llego }
        b.reloj.avanzar(29_000) // la vuelta 1 empieza a t0+44
        commit.abrir()
        b.bombearHasta("la vuelta 1 vació su cuerpo", enLectura)
        assertEquals("terminó de escribir antes del techo", t0 + 44_000, b.reloj.ahora())
        b.reloj.avanzar(5_000) // la respuesta se lee a t0+49
        vaciado.abrir()
        b.bombearHasta("el reverso confirmado se guardó") { b.fila(s.id)!!.estado == EstadoDelIntento.NO_SE_COBRO }

        val f = b.fila(s.id)!!
        assertTrue(f.reversoSalio)
        assertEquals(EstadoDelReverso.CONFIRMADO, f.reverso)
        val envio = b.reversos.single()
        assertTrue(envio.cuerpoVaciado)
        assertTrue(envio.bytes > 0)
        assertEquals(1, b.blumon.simulador.pedidas(REVERSO, s.id).size)
        assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_COBRO, efectivo = true, otraTarjeta = true), textoDeLaCajera(f, trabajoVivo = false))
    }

    @Test(timeout = T) fun `vuelta cortada entre el flush y LEYENDO cuenta como salida`() = banco { b ->
        val f = vueltaCortada(b, regreso = true)
        assertTrue("el cuerpo sí salió (Task 3)", f.reversoSalio)
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(listOf(true), b.reversos.map { it.cuerpoVaciado })
    }

    @Test(timeout = T) fun `vuelta cortada antes del flush final no cuenta`() = banco { b ->
        val f = vueltaCortada(b, regreso = false)
        assertFalse("L2: sin el flush final no hay evidencia de salida", f.reversoSalio)
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(listOf(false), b.reversos.map { it.cuerpoVaciado })
        assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, efectivo = false, otraTarjeta = true), textoDeLaCajera(f, trabajoVivo = false))
    }

    /**
     * La vuelta 1 empieza a t0+44 (su cuerpo debe quedar escrito a t0+45) y se detiene en el `flush` final, antes ([regreso] =
     * false) o después ([regreso] = true); el reloj llega a t0+45 y el vigía (Task 15: en el reloj virtual) la corta ahí.
     * Blumon contestaría `TX_007`.
     */
    private fun vueltaCortada(b: BancoSobreLaBase, regreso: Boolean): IntentoEntity {
        val t0 = b.reloj.ahora()
        val s = b.venta(30)
        salida(b, s)
        val commit = Pausa()
        val enElFlush = Pausa()
        b.antesDelCommit = { if (it == COMPROMISO) commit.detener() }
        b.alVaciar = { terminado, r -> if (terminado && r == regreso) enElFlush.detener() }
        b.reloj.avanzar(15_000)
        b.bombearHasta("el compromiso llegó a su commit") { commit.llego }
        b.reloj.avanzar(29_000)
        commit.abrir()
        b.bombearHasta("la vuelta 1 llegó al flush") { enElFlush.llego }
        assertTrue("sin mover el reloj el vigía no corta", b.reversos.isEmpty())
        b.reloj.avanzar(1_000) // t0+45: el plazo del cuerpo de la vuelta
        b.bombearHasta("el vigía cortó la vuelta") { b.reversos.isNotEmpty() }
        enElFlush.abrir()
        b.bombearHasta("el plazo cerró el folio") { b.fila(s.id)!!.estado != EstadoDelIntento.ENVIADO }
        assertEquals(t0 + 45_000, b.reloj.ahora())
        return b.fila(s.id)!!
    }

    @Test(timeout = T) fun `el reloj de pantalla solo lee`() = banco { b ->
        val s = b.venta(20)
        val cobro = salida(b, s)
        // La vuelta 1 empieza a t0+25 (su reloj de afuera vence a t0+36) y Blumon la retiene ya leída: a t0+30 está en vuelo
        // (en lectura), con su reclamo ya escrito.
        val commit = Pausa()
        val vaciado = Pausa()
        b.antesDelCommit = { if (it == COMPROMISO) commit.detener() }
        val enLectura = detenerAlContestar(b, vaciado)
        b.reloj.avanzar(15_000)
        b.bombearHasta("el compromiso llegó a su commit") { commit.llego }
        b.reloj.avanzar(10_000)
        commit.abrir()
        b.bombearHasta("la vuelta 1 vació su cuerpo", enLectura)
        val antes = b.fila(s.id)!!
        assertEquals(EstadoDelReverso.RECLAMADO, antes.reverso)

        b.reloj.avanzar(5_000) // t0+30, con la vuelta en vuelo
        b.bombearHasta("el cobro soltó a la cajera") { cobro.isCompleted }
        assertEquals(EventoDeCobro.PorConfirmar(s.importeCentavos), cobro.getCompleted().last())
        b.bombearDurante(MEDIO_SEGUNDO)
        val a30 = b.fila(s.id)!!
        assertEquals("el reloj de pantalla no escribe", antes, a30)
        assertEquals(antes.actualizadoEnMs, a30.actualizadoEnMs)

        vaciado.abrir()
        b.bombearHasta("el reverso confirmado se guardó") { b.fila(s.id)!!.estado == EstadoDelIntento.NO_SE_COBRO }
    }

    @Test(timeout = T) fun `una segunda tarjeta durante el reverso de otra no le roba tiempo`() = banco { b ->
        val t0 = b.reloj.ahora()
        val a = b.venta(40) // RQ_006, RQ_006 y REVERSADA: tres vueltas
        salida(b, a)
        val vaciados = CopyOnWriteArrayList<Long>()
        b.alVaciar = { terminado, regreso -> if (terminado && regreso) vaciados += b.reloj.ahora() }
        b.reloj.avanzar(15_000)
        b.bombearHasta("salió la vuelta 1") { vaciados.isNotEmpty() }

        val otra = b.venta(0)
        assertEquals("la segunda tarjeta ni espera ni anota", listOf(EventoDeCobro.TerminalOcupada), b.esperar(b.cobrar(otra)))
        assertNull(b.fila(otra.id))

        while (b.fila(a.id)!!.estado != EstadoDelIntento.NO_SE_COBRO) {
            assertTrue("el reverso de A no terminó antes del techo: $vaciados", b.reloj.ahora() < t0 + 45_000)
            b.bombearDurante(50)
            b.reloj.avanzar(250)
        }
        assertEquals(3, vaciados.size)
        assertTrue("la vuelta 3 salió antes de t0+45: $vaciados", vaciados[2] < t0 + 45_000)
        assertTrue(b.blumon.simulador.pedidas(VENTA, otra.id).isEmpty())
    }

    private companion object {
        const val T = 60_000L
        const val MEDIO_SEGUNDO = 500L
        const val COMPROMISO = "comprometerYReclamar"
    }
}
