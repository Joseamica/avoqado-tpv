package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EvidenciaCapturada
import com.avoqado.cobropropio.dominio.EvidenciaDelChip
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.ResultadoKernel
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.OnlineResult
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/**
 * Bloque 2 (chip con NIP): la reserva con chip, la cancelación, el aviso de la ranura y la segunda generación con su evidencia, con una
 * PAX de mentira. Datos SINTÉTICOS.
 */
class LectorChipTest {

    private val a = AttemptId.nuevo()
    private val b = AttemptId.nuevo()
    private val conRed = object : Red { var hay = true; override fun hayRed() = hay }
    private val reloj = RelojFalso()
    private val pax = PaxDeMentira().apply { codigoDeContacto = 0 }

    /** Los dos caminos por los que llega una orden de detener: [LectorPax.detener], o el motor que deja de esperar. */
    private val ordenes = listOf<Pair<String, (LectorPax, Deferred<ResultadoDeLectura>) -> Unit>>(
        "otro detener" to { lector, _ -> lector.detener(a) },
        "el motor deja de esperar" to { _, leyendo -> leyendo.cancel() },
    )

    /** Las llamadas a la PAX que no regresan ([seCuelga]) esperan aquí: la prueba lo abre para que regresen tarde. */
    private val regresaTarde = CountDownLatch(1)

    /** Se abre cuando una llamada ya no regresa. */
    private val colgada = CountDownLatch(1)

    @After fun soltarLasColgadas() = regresaTarde.countDown()

    /**
     * Con [sinVigilante] la primera vuelta cae después de la prueba: así la lista de llamadas es exacta. Sin [arranque], el proceso ya
     * inició la PAX y cerró la ranura: esas dos llamadas de la primera reserva con chip sólo las miran las pruebas `l21`.
     */
    private fun lector(
        relojes: RelojesDelLector = sinVigilante,
        paradas: Executor? = null,
        arranque: Boolean = false,
        ahora: () -> Long = reloj::ahora,
    ) = if (paradas == null) {
        LectorPax(pax, conRed, relojes, ahora, ranuraCerradaAlArrancar = !arranque)
    } else {
        LectorPax(pax, conRed, relojes, ahora, paradas, ranuraCerradaAlArrancar = !arranque)
    }

    private fun LectorPax.reservarYa(folio: AttemptId, chip: Boolean = true, operacion: Operacion = Operacion.VENTA, soloChip: Boolean = false) =
        runBlocking { withTimeout(TOPE) { reservar(folio, operacion, IMPORTE, chip, soloChip) } }

    private fun LectorPax.leerYa() = runBlocking { withTimeout(TOPE) { leer(Operacion.VENTA, IMPORTE, ESPERA) } }

    private fun <T> hasta(flujo: StateFlow<T>, valor: T) = runBlocking { withTimeout(TOPE) { flujo.first { it == valor } } }

    private fun aguanta(l: CountDownLatch) = check(l.await(TOPE, TimeUnit.MILLISECONDS)) { "prueba colgada" }

    // ───────────── La reserva ─────────────

    @Test fun `l9 ranura ocupada al reservar arma sin chip y avisa RetiraLaAnterior antes de regresar`() {
        pax.ranura = { true }
        val lector = lector()
        assertTrue(lector.reservarYa(a))
        assertEquals(AvisoDelLector.RetiraLaAnterior(a), lector.aviso.value)
        assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
        lector.alDia()
        assertEquals(listOf("chip:ranura") + ANTENA + "chip:ranura", pax.pasosConChip())
    }

    /**
     * Inyecta la ranura: ocupada en la reserva, vacía cuando el folio ya se soltó sin leer. La segunda vuelta vigila que se vuelva a encender. La
     * consulta que ve la tarjeta tarda de más: a tiempo, la de la segunda vuelta sería de esa venta y no habría aviso (`l42`).
     */
    @Test fun `l9b el aviso que nace en la reserva tiene vigilante`() {
        val ocupada = AtomicBoolean()
        pax.ranura = { ocupada.get().also { if (it) reloj.adelantar(600) } }
        val lector = lector(vigilanteRapido)
        for (folio in listOf(a, b)) {
            ocupada.set(true)
            assertTrue(lector.reservarYa(folio))
            assertEquals(AvisoDelLector.RetiraLaAnterior(folio), lector.aviso.value)
            lector.detener(folio)
            assertEquals(Cierre.NO_SE_ABRIO, lector.soltar(folio))
            ocupada.set(false)
            hasta(lector.aviso, AvisoDelLector.Nada)
        }
    }

    /** Detiene con un latch la vuelta que la ve vacía por segunda vez, y ahí cambia el aviso; la reserva de B espera a que esa vuelta acabe. */
    @Test fun `l9c el vigilante no pisa un aviso que no es de ranura`() {
        val consultas = AtomicInteger()
        val enLaVuelta = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        pax.ranura = {
            when (consultas.incrementAndGet()) {
                1 -> true
                3 -> { enLaVuelta.countDown(); aguanta(seguir); false }
                else -> false
            }
        }
        val lector = lector(vigilanteRapido)
        assertTrue(lector.reservarYa(a))
        lector.detener(a)
        lector.soltar(a)
        aguanta(enLaVuelta)
        val nip = AvisoDelLector.PideNip(AttemptId.nuevo(), 1)
        lector.ponerAviso(nip)
        seguir.countDown()
        assertTrue(lector.reservarYa(b)) // por el mismo hilo: cuando regresa, la vuelta ya terminó
        assertEquals(nip, lector.aviso.value)
    }

    /**
     * Detiene el hilo del lector en el sondeo de A hasta que la vuelta del vigilante ya venció, y pide la lectura de B al publicarse
     * el informe de A (en ese mismo hilo): la vuelta queda formada ANTES que la lectura de B, y aun así la antena no espera a la ranura.
     */
    @Test fun `l9d el vigilante no consulta la ranura con una lectura pedida y sigue al cerrarla`() {
        val ocupada = AtomicBoolean(true)
        pax.ranura = ocupada::get
        val lector = lector(vigilanteRapido)
        assertTrue(lector.reservarYa(a))
        val sondeos = AtomicInteger()
        pax.sondeo = {
            if (sondeos.incrementAndGet() == 1) {
                val hasta = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(20 * vigilanteRapido.consultaDeRanuraMs)
                while (System.nanoTime() < hasta) Thread.yield()
            }
            Sondeo.TARJETA
        }
        val deB = AtomicReference<Deferred<ResultadoDeLectura>?>(null)
        val desde = AtomicInteger()
        runBlocking {
            val observador = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                lector.informes.collect { i ->
                    if (i?.folio == a) {
                        check(lector.siguienteFolio(b))
                        desde.set(pax.pasosConChip().size)
                        deB.set(this@runBlocking.async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) })
                    }
                }
            }
            withTimeout(TOPE) {
                assertTrue(lector.leer(Operacion.VENTA, IMPORTE, ESPERA) is ResultadoDeLectura.Leida)
                assertTrue(deB.get()!!.await() is ResultadoDeLectura.Leida)
            }
            observador.cancel()
        }
        assertEquals(ANTENA, pax.pasosConChip().drop(desde.get()).take(ANTENA.size))
        assertEquals(AvisoDelLector.RetiraLaAnterior(a), lector.aviso.value)
        ocupada.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
    }

    /** Inyecta una consulta que lanza, para que el aviso siga siendo el de A con B ya reservado. B sólo reservó: la vuelta no calla por él. */
    @Test fun `l9h un dueno que solo reservo no deja pegado el aviso de la venta anterior`() {
        for (chip in listOf(true, false)) {
            val lanza = AtomicBoolean()
            val ocupada = AtomicBoolean(true)
            pax.ranura = { check(!lanza.get()); ocupada.get() }
            val lector = lector(vigilanteRapido)
            assertTrue(lector.reservarYa(a))
            lector.soltar(a)
            lanza.set(true)
            assertTrue(lector.reservarYa(b, chip))
            assertEquals(AvisoDelLector.RetiraLaAnterior(a), lector.aviso.value)
            ocupada.set(false)
            lanza.set(false)
            hasta(lector.aviso, AvisoDelLector.Nada)
            assertEquals("B seguía de dueño", Cierre.NO_SE_ABRIO, lector.soltar(b))
        }
    }

    /** La medición del laboratorio toma el folio y usa la ranura en su propio hilo. Inyecta la ranura ocupada: el aviso es de A, el dueño es B. */
    @Test fun `l9f con un dueno que usa la PAX en otro hilo el vigilante no consulta la ranura y sigue cuando lo suelta`() {
        val ocupada = AtomicBoolean(true)
        pax.ranura = ocupada::get
        val lector = lector(vigilanteRapido)
        assertTrue(lector.reservarYa(a))
        lector.soltar(a)
        assertTrue(lector.siguienteFolio(b, enOtroHilo = true))
        assertTrue(lector.sinVueltasPendientes())
        val antes = pax.pasosConChip()
        Thread.sleep(25 * vigilanteRapido.consultaDeRanuraMs)
        lector.alDia()
        assertEquals(antes, pax.pasosConChip())
        assertEquals(AvisoDelLector.RetiraLaAnterior(a), lector.aviso.value)
        lector.soltar(b)
        ocupada.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
    }

    /** Detiene con un latch la vuelta del vigilante dentro de su consulta cuando B toma el folio; en la otra vuelta nunca regresa. */
    @Test fun `l9g sinVueltasPendientes espera a la consulta que ya iba en camino y dice que no si se cuelga`() {
        for (regresa in listOf(true, false)) otraVuelta { seCuelga ->
            val consultas = AtomicInteger()
            pax.ranura = { if (consultas.incrementAndGet() > 1) seCuelga(); true }
            val lector = lector(cortos.copy(consultaDeRanuraMs = 2, tramoDelKernelMs = if (regresa) TOPE else 2_000))
            assertTrue(lector.reservarYa(a))
            lector.soltar(a)
            aguanta(colgada)
            assertTrue(lector.siguienteFolio(b, enOtroHilo = true))
            runBlocking {
                val libre = async(Dispatchers.IO) { lector.sinVueltasPendientes() }
                assertNull("con la consulta adentro", withTimeoutOrNull(100) { libre.join() })
                if (regresa) regresaTarde.countDown()
                assertEquals(regresa, withTimeout(2 * TOPE) { libre.await() })
            }
        }
    }

    /** Sin vigilante que ayude: la venta que arma el chip no puede pedir que se retire la tarjeta de antes, que ya no está. */
    @Test fun `l9e la reserva que ve la ranura vacia quita el aviso de la anterior`() {
        pax.ranura = { true }
        val lector = lector()
        assertTrue(lector.reservarYa(a))
        lector.soltar(a)
        pax.ranura = { false }
        assertTrue(lector.reservarYa(b))
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
        assertNull(lector.soloAntena.value)
    }

    /** Inyecta el reloj: la consulta lo adelanta. Una lenta no abre el chip, pero si vio una tarjeta lo dice. Con 500 ms justos todavía vale. */
    @Test fun `l10 consulta de mas de 500 ms sondea solo la antena y solo avisa si habia tarjeta`() {
        for (ocupada in listOf(false, true)) {
            pax.llamadas.clear()
            pax.ranura = { reloj.adelantar(600); ocupada }
            val lector = lector()
            assertTrue(lector.reservarYa(a))
            assertEquals("ocupada $ocupada", if (ocupada) AvisoDelLector.RetiraLaAnterior(a) else AvisoDelLector.Nada, lector.aviso.value)
            assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
            lector.alDia()
            val alFinal = if (ocupada) listOf("chip:ranura") else emptyList() // la del cierre, como en `l9`
            assertEquals("ocupada $ocupada", listOf("chip:ranura") + ANTENA + alFinal, pax.pasosConChip())
            assertNull("se suelta al terminar de leer", lector.soloAntena.value)
        }
        pax.llamadas.clear()
        pax.ranura = { reloj.adelantar(500); false }
        assertTrue(lector().reservarYa(a))
        assertEquals(listOf("chip:ranura", "chip:prepararContacto 2550"), pax.pasosConChip())
    }

    @Test fun `l10b consulta que lanza arma sin chip y sin aviso`() {
        pax.ranura = { error("sin ranura") }
        val lector = lector()
        assertTrue(lector.reservarYa(a))
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
        assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
        assertEquals(listOf("chip:ranura") + ANTENA, pax.pasosConChip())
    }

    @Test fun `l11 contacto que falla al preparar deja el camino de hoy`() {
        for (falla in listOf<PaxDeMentira.() -> Unit>({ codigoDeContacto = -1 }, { alPrepararContacto = { error("sin contacto") } })) {
            pax.llamadas.clear()
            pax.falla()
            val lector = lector()
            assertTrue(lector.reservarYa(a))
            assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
            assertEquals(ANTENA, pax.pasos())
            assertEquals(listOf("chip:ranura", "chip:prepararContacto 2550") + ANTENA, pax.pasosConChip())
        }
    }

    @Test fun `l11b reservar sin chip no hace ni una llamada mas que hoy`() {
        val lector = lector()
        assertTrue(lector.reservarYa(a, chip = false))
        assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
        assertEquals(ANTENA, pax.pasosConChip())
        // Una cancelación con tarjeta tampoco, aunque pida chip.
        pax.llamadas.clear()
        assertTrue(lector.reservarYa(b, chip = true, operacion = Operacion.CANCELACION))
        assertEquals(emptyList<String>(), pax.llamadas)
    }

    /** Detiene con un latch la preparación del contacto. `UNDISPATCHED`: si `reservar` no esperara, ya habría regresado. */
    @Test fun `l33 reservar no regresa hasta terminar de preparar el contacto`() = runBlocking {
        val preparando = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        pax.alPrepararContacto = { preparando.countDown(); aguanta(seguir) }
        val lector = lector()
        val reserva = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(a, Operacion.VENTA, 9_900L, true) }
        aguanta(preparando)
        assertTrue(reserva.isActive)
        seguir.countDown()
        assertTrue(withTimeout(TOPE) { reserva.await() })
        assertEquals("el importe real de la venta", listOf("chip:ranura", "chip:prepararContacto 9900"), pax.pasosConChip())
    }

    // ───────────── La cancelación ─────────────

    @Test fun `l30 detener entre reservar y leer libera la reserva en soltar y cierra lo preparado`() {
        val lector = lector()
        assertTrue(lector.reservarYa(a))
        lector.detener(a)
        assertEquals(Cierre.NO_SE_ABRIO, lector.soltar(a))
        assertTrue(lector.reservarYa(b))
        assertEquals(CERRADO_ANTES_DE_B, pax.pasosConChip())
    }

    /** Detiene con un latch la preparación de A; mientras, la detienen y la sueltan, y B ya pidió su reserva. */
    @Test fun `l30b cancelar con la preparacion en vuelo cierra en la misma tarea antes de la reserva siguiente`() = conAPreparando { lector, deA, seguir ->
        lector.detener(a)
        assertEquals(Cierre.NO_SE_ABRIO, lector.soltar(a))
        val deB = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) }
        seguir.countDown()
        assertFalse(withTimeout(TOPE) { deA.await() })
        assertTrue(withTimeout(TOPE) { deB.await() })
        assertEquals(CERRADO_ANTES_DE_B, pax.pasosConChip())
    }

    /** Detiene con un latch la preparación de A. El motor no llama `soltar` cuando `reservar` dice `false`: la reserva se suelta sola. */
    @Test fun `l30c detener con la preparacion en vuelo contesta false y deja libre el lector`() = conAPreparando { lector, deA, seguir ->
        lector.detener(a)
        seguir.countDown()
        assertFalse(withTimeout(TOPE) { deA.await() })
        assertNull(lector.soloAntena.value)
        assertTrue(withTimeout(TOPE) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) })
        assertEquals(CERRADO_ANTES_DE_B, pax.pasosConChip())
    }

    /** Detiene con un latch la preparación de A y cancela la corrutina que la espera: nada queda tomado ni abierto. */
    @Test fun `l30d dejar de esperar la preparacion suelta la reserva y cierra lo preparado`() = conAPreparando { lector, deA, seguir ->
        deA.cancel()
        deA.join() // termina con la preparación todavía en vuelo: la espera se puede cancelar
        val deB = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) }
        seguir.countDown()
        assertTrue(withTimeout(TOPE) { deB.await() })
        assertEquals(CERRADO_ANTES_DE_B, pax.pasosConChip())
    }

    /** Un folio detenido que de todos modos llega a `leer` (nadie llamó `soltar`): sale como sin chip, y lo preparado se cierra. */
    @Test fun `l30e leer de un folio detenido cierra lo que preparo su reserva`() {
        val lector = lector()
        assertTrue(lector.reservarYa(a))
        lector.detener(a)
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.NO_SE_ABRIO), lector.leerYa())
        assertEquals(Causa.DETENIDA, lector.informes.value!!.causa)
        lector.alDia()
        assertEquals(CHIP_ARMADO + "preparar 2550" + "chip:cerrarIcc" + "chip:ranura", pax.pasosConChip())
        assertTrue(lector.siguienteFolio(b))
    }

    /** Detiene con un latch la parada ya en curso (ejecutor manual en otro hilo) mientras el sondeo regresa: el guion la espera. */
    @Test fun `l31a la parada despachada antes de que el sondeo regrese se espera antes de soltar`() {
        val enLaParada = CountDownLatch(1)
        val seguirLaParada = CountDownLatch(1)
        val primera = AtomicBoolean(true)
        pax.alPararSondeo = { if (primera.getAndSet(false)) { enLaParada.countDown(); aguanta(seguirLaParada) } }
        detenerSondeando { paradas, regresaElSondeo, guionEsperando, sigueTomado ->
            val parada = paradas.remove()
            val ayudante = thread(isDaemon = true) { parada.run() }
            aguanta(enLaParada)
            regresaElSondeo()
            guionEsperando(parada)
            sigueTomado(listOf("preparar 2550", "sondear 30000", "pararSondeo"))
            seguirLaParada.countDown()
            ayudante.join(TOPE)
        }
    }

    /** Ejecutor manual: el sondeo regresa con la parada todavía sin correr; la reserva no se suelta hasta que la prueba la corre. */
    @Test fun `l31b si el sondeo regresa antes de correr la parada la reserva no se suelta hasta que la parada termina`() {
        detenerSondeando { paradas, regresaElSondeo, guionEsperando, sigueTomado ->
            regresaElSondeo()
            guionEsperando(paradas.element())
            sigueTomado(listOf("preparar 2550", "sondear 30000"))
            paradas.remove().run()
        }
    }

    /**
     * Ejecutor manual con dos órdenes: sus paradas terminan en los dos órdenes posibles (dos `detener` a la vez registran en uno y
     * encargan en el otro). Con una todavía pendiente, sea cual sea, el lector no se suelta: le caería al sondeo del folio siguiente.
     */
    @Test fun `l31c dos ordenes encargan dos paradas y la reserva no se suelta hasta que terminan las dos`() {
        for (primeroLaUltima in listOf(false, true)) {
            detenerSondeando(ordenes = 2) { paradas, regresaElSondeo, guionEsperando, sigueTomado ->
                regresaElSondeo()
                val enOrden = paradas.toList().let { if (primeroLaUltima) it.reversed() else it }
                enOrden.first().run()
                guionEsperando(enOrden.last())
                sigueTomado(listOf("preparar 2550", "sondear 30000", "pararSondeo"))
                enOrden.last().run()
            }
        }
    }

    /**
     * La PAX de mentira ignora la primera parada (como si cayera antes de que el sondeo arrancara): sólo la segunda lo despierta. La
     * venta es sin chip, y la segunda orden llega por los dos caminos de hoy: otro `detener`, o el motor que deja de esperar.
     */
    @Test fun `l31d una parada perdida se repite con la segunda orden y el lector queda libre`() {
        val segundas = listOf<Pair<String, (LectorPax, Deferred<ResultadoDeLectura>) -> Unit>>(
            "otro detener" to { lector, _ -> lector.detener(a) },
            "el motor deja de esperar" to { _, leyendo -> leyendo.cancel() },
        )
        for ((caso, segunda) in segundas) {
            val enSondeo = CountDownLatch(1)
            val perdida = CountDownLatch(1)
            val obedecida = CountDownLatch(1)
            pax.sondeo = { enSondeo.countDown(); aguanta(obedecida); Sondeo.PARADO }
            pax.alPararSondeo = { if (perdida.count > 0) perdida.countDown() else obedecida.countDown() }
            val lector = lector()
            runBlocking {
                assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, false))
                val leyendo = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
                aguanta(enSondeo)
                lector.detener(a)
                aguanta(perdida)
                segunda(lector, leyendo)
                aguanta(obedecida)
                assertTrue(caso, withTimeout(TOPE) { lector.reservar(b, Operacion.VENTA, IMPORTE, false) })
                assertEquals(caso, Causa.DETENIDA, lector.informes.value!!.causa)
                if (!leyendo.isCancelled) assertEquals(caso, ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), leyendo.await())
            }
        }
    }

    /** Ejecutor manual: un folio detenido antes de sondear no encarga ninguna parada, se le ordene las veces que se le ordene. */
    @Test fun `l31e detener dos veces antes de sondear no encarga ninguna parada`() {
        val paradas = ConcurrentLinkedQueue<Runnable>()
        val lector = lector(paradas = Executor { paradas.add(it) })
        assertTrue(lector.reservarYa(a, chip = false))
        repeat(2) { lector.detener(a) }
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.NO_SE_ABRIO), lector.leerYa())
        assertEquals(0, paradas.size)
        assertEquals(listOf("preparar 2550"), pax.pasos())
    }

    // ───────────── `soloAntena` ─────────────

    /** Inyecta el reloj en el caso de los 600 ms; el valor se mira en cuanto `reservar` regresa. */
    @Test fun `l36 soloAntena dice el folio cuando el chip no quedo armado por cada causa y vuelve a null al soltar`() {
        val causas = listOf<Pair<String, PaxDeMentira.() -> Unit>>(
            "ocupada" to { ranura = { true } },
            "lanza" to { ranura = { error("sin ranura") } },
            "tarda 600 ms" to { ranura = { this@LectorChipTest.reloj.adelantar(600); false } },
            "contacto -1" to { ranura = { false }; codigoDeContacto = -1 },
        )
        for ((causa, arma) in causas) {
            pax.arma()
            val lector = lector()
            assertTrue(causa, lector.reservarYa(a))
            assertEquals(causa, a, lector.soloAntena.value)
            lector.soltar(b) // otro folio no lo cambia
            assertEquals(causa, a, lector.soloAntena.value)
            lector.soltar(a)
            assertNull(causa, lector.soloAntena.value)
        }
    }

    @Test fun `l36b con el chip armado y con reservar sin chip soloAntena sigue null`() {
        val lector = lector()
        assertTrue(lector.reservarYa(a))
        assertNull(lector.soloAntena.value)
        lector.soltar(a)
        assertTrue(lector.reservarYa(b, chip = false))
        assertNull(lector.soloAntena.value)
    }

    /** Inyecta la ranura: ocupada en la reserva y vacía con la venta todavía viva. */
    @Test fun `l36c al sacar la tarjeta anterior el aviso pasa a Nada y soloAntena sigue en el folio hasta soltar`() {
        val ocupada = AtomicBoolean(true)
        pax.ranura = ocupada::get
        val lector = lector(vigilanteRapido)
        assertTrue(lector.reservarYa(a))
        ocupada.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
        assertEquals(a, lector.soloAntena.value)
        lector.soltar(a)
        assertNull(lector.soloAntena.value)
    }

    // ───────────── El chip: sondeo, NIP y entrega ─────────────

    @Test fun `l1a ranura vacia arma el chip con un solo sondeo de las dos`() {
        val lector = lector(buzonCorto)
        assertTrue(lector.reservarYa(a))
        assertEquals(CHIP_ARMADO, pax.pasosConChip())
        assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
        lector.alDia()
        val pasos = pax.pasosConChip()
        assertEquals(listOf("preparar 2550", "chip:sondearAmbos 30000", "chip:leerChip"), pasos.subList(2, 5))
        assertEquals("un solo sondeo", 1, pasos.count { "sondear" in it })
    }

    @Test fun `l1e toque inmediato tras reservar, entre leer y el sondeo solo va preparar`() {
        val casos = listOf<Triple<String, PaxDeMentira.() -> Unit, String>>(
            Triple("chip armado", {}, "chip:sondearAmbos 30000"),
            Triple("ranura ocupada", { ranura = { true } }, "sondear 30000"),
            Triple("contacto -1", { ranura = { false }; codigoDeContacto = -1 }, "sondear 30000"),
        )
        for ((caso, arma, sondeo) in casos) {
            pax.llamadas.clear()
            pax.arma()
            val lector = lector(buzonCorto)
            assertTrue(caso, lector.reservarYa(a))
            val desde = pax.pasosConChip().size
            assertTrue(caso, lector.leerYa() is ResultadoDeLectura.Leida)
            assertEquals(caso, listOf("preparar 2550", sondeo), pax.pasosConChip().drop(desde).take(2))
            lector.alDia()
        }
    }

    /** El buzón de 120 s detiene el guion en `LEIDA`: la lectura llega con la ranura abierta, y sólo [LectorPax.dejar] la cierra. */
    @Test fun `l1b chip con NIP bien entrega Leida de chip Mastercard sin cerrar la ranura`() {
        val lector = lector()
        val r = lector.cobrarConChip() as ResultadoDeLectura.Leida
        assertEquals(Cierre.SIN_ACREDITAR, r.cierre)
        with(r.lectura) {
            assertEquals(Marca.MASTERCARD, kernel)
            assertEquals(Entrada.CHIP, entrada)
            assertEquals(ResultadoKernel.PIDE_BANCO, resultado)
            assertEquals(RetCode.EMV_OK, codigoKernel)
            assertEquals(Cvm.PIN, cvm)
            assertEquals("4444", ultimos4())
        }
        lector.enElBuzon()
        val hastaElBuzon = listOf("preparar 2550", "chip:sondearAmbos 30000", "chip:leerChip", "chip:ranura")
        assertEquals("sin cerrar nada", hastaElBuzon, pax.pasosSinTags().drop(2))
        assertFalse("sigue tomado mientras espera al banco", lector.siguienteFolio(b))
        assertEquals(Cierre.SIN_ACREDITAR, lector.soltar(a))

        lector.dejar(a, RespuestaDelBanco.SinRespuesta)
        lector.alDia()
        assertEquals(CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(6))
        with(lector.informes.value!!) {
            assertEquals(Causa.LEIDA, causa)
            assertEquals(Cierre.ACREDITADO, cierre)
            assertEquals(2_550L, importeDelKernel)
        }
        assertEquals(Cierre.ACREDITADO, lector.soltar(a))
        assertTrue(lector.siguienteFolio(b))
    }

    /** El 4F dice Visa y el 84 Mastercard: gana el 84. Sin 84 no hay marca aunque venga el 4F. */
    @Test fun `l1h la Leida de chip trae 4F entre sus tags y la marca sale del 84`() {
        for ((tags, marca) in listOf(MASTERCARD_CON_NIP to Marca.MASTERCARD, (MASTERCARD_CON_NIP - 0x84) to null)) {
            pax.tagsDelChip = tags + (0x4F to hex("A0000000031010"))
            val lector = lector(buzonCorto)
            assertEquals(marca, (lector.cobrarConChip() as ResultadoDeLectura.Leida).lectura.kernel)
            lector.alDia()
            assertEquals(pax.tagsDelChip.keys, lector.informes.value!!.tagsPresentes)
        }
    }

    /** El aviso se mira dentro de cada llamada del kernel: es lo que ve el cliente cuando se abre el teclado. */
    @Test fun `l3 dos avisos de NIP siguen leyendo y el aviso dice el numero`() {
        val lector = lector(buzonCorto)
        val vistos = mutableListOf<Pair<Int, AvisoDelLector>>()
        pax.lecturaDelChip = { o -> repeat(2) { vistos += o.pideNip() to lector.aviso.value }; PIDE_BANCO }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        assertEquals(List(2) { RetCode.EMV_OK to AvisoDelLector.PideNip(a, it + 1) }, vistos)
    }

    @Test fun `l3b NIP incorrecto y luego correcto en la misma lectura entrega una sola Leida`() {
        pax.lecturaDelChip = { o -> repeat(2) { o.pideNip() }; PIDE_BANCO }
        val lector = lector(buzonCorto)
        val r = lector.cobrarConChip() as ResultadoDeLectura.Leida
        assertEquals(Cvm.PIN, r.lectura.cvm)
        lector.alDia()
        assertEquals(1, pax.pasosConChip().count { it == "chip:leerChip" })
        assertEquals(Causa.LEIDA, lector.informes.value!!.causa)
    }

    /** El primer número es el de la tarjeta (medido: Visa y Amex, 3; Mastercard, 9); los siguientes los resta el puente de PAX por cada aviso. */
    @Test fun `l3c el aviso dice que es el ultimo intento solo cuando a la tarjeta le queda uno`() {
        for ((quedan, ultimos) in listOf(listOf(3, 2, 1) to listOf(false, false, true), listOf(9, 8, 7) to List(3) { false })) {
            val lector = lector(buzonCorto)
            val vistos = mutableListOf<AvisoDelLector>()
            pax.lecturaDelChip = { o -> for (n in quedan) { o.pideNip(n); vistos += lector.aviso.value }; PIDE_BANCO }
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            lector.alDia()
            assertEquals(ultimos.mapIndexed { i, ultimo -> AvisoDelLector.PideNip(a, i + 1, ultimo) }, vistos)
        }
    }

    @Test fun `l3d una tarjeta que llega con un solo intento lo dice desde el primer aviso`() {
        val lector = lector(buzonCorto)
        var visto: AvisoDelLector? = null
        pax.lecturaDelChip = { o -> o.pideNip(quedan = 1); visto = lector.aviso.value; PIDE_BANCO }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        assertEquals(AvisoDelLector.PideNip(a, 1, ultimo = true), visto)
    }

    /** También si el kernel ignora la cancelación y dice que todo salió bien: la respuesta es pegajosa. */
    @Test fun `l4 el cuarto aviso cancela y sale Cortada NIP_INCORRECTO`() {
        for (fin in listOf(codigo(RetCode.EMV_USER_CANCEL), PIDE_BANCO)) {
            val respuestas = mutableListOf<Int>()
            pax.lecturaDelChip = { o -> repeat(5) { respuestas += o.pideNip() }; fin }
            val lector = lector()
            assertEquals(ResultadoDeLectura.Cortada(fin.codigo, Cierre.ACREDITADO, CausaDelChip.NIP_INCORRECTO), lector.cobrarConChip())
            assertEquals(List(3) { RetCode.EMV_OK } + List(2) { RetCode.EMV_USER_CANCEL }, respuestas)
            assertEquals(Causa.KERNEL, lector.informes.value!!.causa)
        }
    }

    @Test fun `l4b NIP en linea regresa EMV_USER_CANCEL y nunca EMV_NO_PASSWORD`() {
        for (fin in listOf(codigo(RetCode.EMV_USER_CANCEL), PIDE_BANCO)) {
            var respuesta = 0
            pax.lecturaDelChip = { o -> respuesta = o.onCardHolderPwd(true, 3, null); fin }
            val lector = lector()
            assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
            assertEquals(RetCode.EMV_USER_CANCEL, respuesta)
        }
    }

    /**
     * Inyecta la falla dentro del oyente: quien escucha el aviso trae un despachador que lanza al publicarse el `PideNip`. El kernel ignora
     * la cancelación y dice que todo salió bien.
     */
    @Test fun `l4c un oyente que falla cancela y no sale ninguna Leida`() {
        val lector = lector(buzonCorto)
        val queLanza = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                check(lector.aviso.value !is AvisoDelLector.PideNip)
                block.run()
            }
        }
        CoroutineScope(queLanza).launch { lector.aviso.collect {} }
        var respuesta = 0
        pax.lecturaDelChip = { o -> respuesta = o.pideNip(); PIDE_BANCO }
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
        assertEquals("la falla sí se inyectó", RetCode.EMV_USER_CANCEL, respuesta)
    }

    /** D2: su banco la deja pasar con firma o sin comprobación; el kernel nunca llama al oyente. */
    @Test fun `l4d una tarjeta que no pide NIP se entrega con su comprobacion y sin abrir el teclado`() {
        for ((tag9F34, cvm) in listOf("1E0300" to Cvm.FIRMA, "1F0302" to Cvm.SIN_CVM, "3F0000" to Cvm.SIN_CVM)) otraVuelta {
            pax.tagsDelChip = MASTERCARD_CON_NIP + mapOf(0x9F34 to hex(tag9F34), 0x95 to hex("0000000000")) +
                mapOf(0x82 to hex(if (tag9F34 == "3F0000") "2000" else "3000")) // sólo la de 3F0000 dice que no comprueba a nadie
            pax.lecturaDelChip = { PIDE_BANCO }
            val lector = lector(buzonCorto)
            val vistos = lector.avisosDurante {
                assertEquals(tag9F34, cvm, (lector.cobrarConChip() as ResultadoDeLectura.Leida).lectura.cvm)
            }
            assertFalse("$vistos", vistos.any { it is AvisoDelLector.PideNip })
        }
    }

    /**
     * D2: si el NIP se pidió, la venta sólo sale con él verificado. El kernel puede pasar a firma y pedir el banco: el lector lo entrega como
     * OTRO, que ningún perfil admite, y el chip se cierra con el banco que no contesta, como toda lectura no admitida.
     */
    @Test fun `l4e con el NIP pedido, acabar en firma o sin CVM se entrega como OTRO`() {
        for (tag9F34 in listOf("1E0300", "1F0302", "3F0000")) for (tvr in listOf("0000000000", "0000100000", "0000080000")) otraVuelta {
            pax.tagsDelChip = MASTERCARD_CON_NIP + mapOf(0x9F34 to hex(tag9F34), 0x95 to hex(tvr), 0x82 to hex("3000"))
            pax.lecturaDelChip = { o -> o.pideNip(); PIDE_BANCO }
            tarjetaAdentro()
            val lector = lector()
            assertEquals("$tag9F34 $tvr", Cvm.OTRO, (lector.cobrarConChip() as ResultadoDeLectura.Leida).lectura.cvm)
            lector.enElBuzon()
            // Lo que hace el motor con toda lectura no admitida: el chip se cierra y su evidencia lo dice.
            lector.dejar(a, RespuestaDelBanco.SinRespuesta)
            lector.alDia()
            assertEquals(
                "$tag9F34 $tvr", Triple(Causa.LEIDA, Cierre.ACREDITADO, "SIN_RESPUESTA|OK:TC"),
                lector.informes.value!!.run { Triple(causa, cierre, evidencia) },
            )
        }
    }

    @Test fun `l5 teclado vencido -8 sale Cortada NIP_NO_TECLEADO`() = corta(RetCode.EMV_TIME_OUT, CausaDelChip.NIP_NO_TECLEADO)

    @Test fun `l6 tecla roja -7 sale Cancelada`() {
        pax.lecturaDelChip = { o -> o.pideNip(); codigo(RetCode.EMV_USER_CANCEL) }
        val lector = lector()
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
        assertEquals(Causa.KERNEL, lector.informes.value!!.causa)
        assertEquals(RetCode.EMV_USER_CANCEL, lector.informes.value!!.codigo)
        lector.alDia()
        assertEquals(CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
    }

    /** -11 lo dan varias cosas: la causa sale del 9F34 y el 95. El segundo caso es un NIP que falló; el tercero, uno que no dice nada. */
    @Test fun `l7 Enter vacio -11 con 95 b3 08 sale Cortada NIP_NO_TECLEADO`() {
        corta(RetCode.EMV_DENIAL, CausaDelChip.NIP_NO_TECLEADO) { tagsDelChip = MASTERCARD_CON_NIP + (0x95 to hex("0000080000")) }
        corta(RetCode.EMV_DENIAL, CausaDelChip.NIP_INCORRECTO) { tagsDelChip = MASTERCARD_CON_NIP + (0x95 to hex("0000800000")) }
        corta(RetCode.EMV_DENIAL, null) { tagsDelChip = MASTERCARD_CON_NIP }
        corta(RetCode.EMV_DENIAL, null) { tagsDelChip = emptyMap() }
    }

    /** El kernel da el mismo -2 si sacaron la tarjeta que si el chip dejó de contestar: con el NIP ya pedido, lo dice la ranura; y si no se sabe, no se afirma. */
    @Test fun `l8 con el NIP ya pedido un -2 solo es TARJETA_RETIRADA si la ranura esta vacia`() {
        val casos = listOf<Pair<() -> Boolean, CausaDelChip?>>(
            { false } to CausaDelChip.TARJETA_RETIRADA,
            { true } to null,
            { error("sin icc") } to null,
        )
        for ((consulta, causa) in casos) otraVuelta {
            tarjetaAdentro(consulta)
            pax.lecturaDelChip = { o -> o.pideNip(); codigo(RetCode.ICC_CMD_ERR) }
            val lector = lector()
            assertEquals(ResultadoDeLectura.Cortada(RetCode.ICC_CMD_ERR, Cierre.ACREDITADO, causa), lector.cobrarConChip())
            assertEquals("no hay segundo intento", 1, pax.sondeosDeAmbos().size)
            assertEquals(Causa.KERNEL, lector.informes.value!!.causa)
            lector.alDia()
            assertEquals("la consulta, antes de cerrar", listOf("chip:ranura") + CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
        }
    }

    /** El kernel dice 0 sin pedir al banco: no es una lectura que se pueda mandar a autorizar. */
    @Test fun `l8b un chip que termina bien sin pedir al banco sale Cortada y nunca Leida`() {
        for (r in listOf(TransResultEnum.RESULT_OFFLINE_APPROVED, TransResultEnum.RESULT_OFFLINE_DENIED, null)) {
            pax.lecturaDelChip = { Kernel(null, RetCode.EMV_OK, r, null) }
            assertEquals(ResultadoDeLectura.Cortada(RetCode.EMV_OK, Cierre.ACREDITADO, null), lector().cobrarConChip())
        }
    }

    @Test fun `l8c leerChip que lanza cierra la ranura y sale Cortada sin codigo`() {
        pax.lecturaDelChip = { o -> o.pideNip(); throw IllegalStateException("5555555555554444") }
        val lector = lector()
        assertEquals(ResultadoDeLectura.Cortada(SIN_CODIGO, Cierre.ACREDITADO), lector.cobrarConChip())
        assertEquals("sólo la clase", "IllegalStateException", lector.informes.value!!.error)
        lector.alDia()
        assertEquals(CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
    }

    // ───────────── El chip que no contesta: sacar la tarjeta y meterla otra vez (P7 bis) ─────────────

    /** La lista exacta: cierra el contacto, mira la ranura hasta verla vacía, y prepara y sondea como una venta nueva con lo que queda de su espera. */
    @Test fun `l41 un chip que no contesta pide sacar la tarjeta y la misma venta la lee al meterla otra vez`() {
        for (n in NO_CONTESTO) otraVuelta {
            noContesta(codigo = n)
            val lector = lector(vigilanteRapido)
            val noRetires = AvisoDelLector.NoRetiresLaTarjeta(a)
            val vistos = lector.avisosDurante {
                assertEquals(Entrada.CHIP, (lector.cobrarConChip() as ResultadoDeLectura.Leida).lectura.entrada)
                lector.enElBuzon()
            }
            assertEquals(
                CHIP_ARMADO + "preparar 2550" + "chip:sondearAmbos 30000" + "chip:leerChip" + "chip:cerrarIcc" + List(3) { "chip:ranura" } +
                    "chip:prepararContacto 2550" + "preparar 2550" + "chip:sondearAmbos 27000" + "chip:leerChip" + "chip:ranura",
                pax.pasosSinTags(),
            )
            assertEquals(
                "ya leída, la ranura se ve vacía",
                listOf(AvisoDelLector.Nada, noRetires, AvisoDelLector.MeteOtraVez(a), noRetires, AvisoDelLector.PideNip(a, 1), noRetires, AvisoDelLector.Nada),
                vistos,
            )
            assertTrue(lector.sesionDeChip(a))
        }
    }

    @Test fun `l41b un chip que no contesta y luego acercan la tarjeta se lee por la antena sin dejar nada del chip`() {
        noContesta { Gano.ANTENA }
        val lector = lector(vigilanteRapido)
        val vistos = lector.avisosDurante {
            val r = lector.cobrarConChip() as ResultadoDeLectura.Leida
            assertEquals(Entrada.SIN_CONTACTO, r.lectura.entrada)
            assertEquals(Cierre.ACREDITADO, r.cierre)
            lector.alDia()
        }
        assertEquals(listOf(AvisoDelLector.Nada, AvisoDelLector.NoRetiresLaTarjeta(a), AvisoDelLector.MeteOtraVez(a), AvisoDelLector.Nada), vistos)
        assertFalse(lector.sesionDeChip(a))
        assertEquals(emptyList<EvidenciaCapturada>(), lector.evidenciasSinTomar())
    }

    /** Inyecta el reloj: la consulta lo adelanta con la tarjeta siempre adentro, hasta que se acaba la espera. */
    @Test fun `l41c un chip que no contesta con la tarjeta siempre adentro sale Cortada al acabarse la espera`() {
        for (n in NO_CONTESTO) otraVuelta {
            noContesta(consultas = Int.MAX_VALUE, codigo = n)
            var alCerrar = 0L
            pax.alCerrar = { alCerrar = reloj.ahora() }
            val lector = lector(vigilanteRapido)
            assertEquals(ResultadoDeLectura.Cortada(n, Cierre.ACREDITADO), lector.cobrarConChip())
            assertEquals("toda su espera, y nada más", ESPERA, alCerrar)
            val pasos = pax.pasosSinTags()
            assertEquals("el contacto, cerrado antes de esperar", "chip:cerrarIcc", pasos[pasos.indexOf("chip:leerChip") + 1])
            assertEquals("no sondea con la tarjeta adentro", 1, pasos.count { "sondear" in it })
            hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
            adentro.set(0)
            hasta(lector.aviso, AvisoDelLector.Nada)
        }
    }

    /** El segundo sondeo gasta justo lo que le pidieron. En la otra vuelta la segunda preparación se come lo que quedaba: con 0 un sondeo no tiene plazo. */
    @Test fun `l41d un chip que no contesta y luego nadie acerca nada sale Vencida sin pasar de su espera`() {
        for (sinTiempo in listOf(false, true)) otraVuelta {
            noContesta {
                reloj.adelantar(pax.pasosConChip().last().substringAfter("chip:sondearAmbos ").toLong())
                Gano.VENCIO
            }
            if (sinTiempo) pax.alPreparar = { if (reloj.ahora() > 0) reloj.adelantar(ESPERA - reloj.ahora()) }
            var alCerrar = 0L
            pax.alCerrar = { alCerrar = reloj.ahora() }
            val lector = lector(vigilanteRapido)
            assertEquals(ResultadoDeLectura.Vencida(Cierre.ACREDITADO), lector.cobrarConChip())
            assertEquals(ESPERA, alCerrar)
            assertEquals("sin tiempo $sinTiempo", if (sinTiempo) listOf(30_000L) else listOf(30_000L, 27_000L), pax.sondeosDeAmbos())
            lector.alDia()
            assertEquals(AvisoDelLector.Nada, lector.aviso.value)
        }
    }

    /** El reloj no corre y la tarjeta no sale: de esa espera sólo lo saca la orden, por cualquiera de sus dos caminos. */
    @Test fun `l41e detener mientras espera a que saquen la tarjeta sale Cancelada`() {
        for (i in ordenes.indices) otraVuelta {
            val esperando = CountDownLatch(1)
            noContesta()
            pax.ranura = { (adentro.get() > 0).also { if (it) esperando.countDown() } }
            val lector = detenerCon(esperando, vigilanteRapido, AvisoDelLector.RetiraLaTarjeta(a), ordenes[i].second)
            assertEquals(listOf(ESPERA), pax.sondeosDeAmbos())
            assertFalse(lector.sesionDeChip(a))
        }
    }

    /** Detiene con un latch el segundo sondeo, ya esperando tarjeta: la orden corre contra él. */
    @Test fun `l41f detener mientras sondea otra vez sale Cancelada`() {
        for (i in ordenes.indices) otraVuelta {
            val enSondeo = CountDownLatch(1)
            noContesta { enSondeo.countDown(); aguanta(pax.parado); Gano.PARADO }
            val lector = detenerCon(enSondeo, vigilanteRapido, orden = ordenes[i].second)
            assertEquals(2, pax.sondeosDeAmbos().size)
            assertFalse(lector.sesionDeChip(a))
        }
    }

    /**
     * La orden cae en la segunda preparación, antes de que haya qué parar: el segundo sondeo nacería sin quien lo pare. Manda también si esa
     * preparación falla o se va la red, como en la primera.
     */
    @Test fun `l41g detener mientras prepara otra vez no sondea`() {
        val fallas = listOf<Pair<String, LectorChipTest.() -> Unit>>(
            "nada falla" to {},
            "código -1" to { pax.codigoDePreparacion = -1 },
            "lanza" to { error("sin kernel") },
            "sin red" to { conRed.hay = false },
        )
        for ((caso, falla) in fallas) otraVuelta {
            noContesta()
            val lector = lector(vigilanteRapido)
            pax.alPreparar = { if (reloj.ahora() > 0) { lector.detener(a); falla() } }
            assertEquals(caso, ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
            assertEquals(caso, 1, pax.sondeosDeAmbos().size)
            lector.alDia()
            assertTrue(caso, lector.siguienteFolio(b))
        }
    }

    /** La orden cae mientras el kernel lee: manda ella, no hay segundo intento, y lo que contesta `sesionDeChip` ya es definitivo. */
    @Test fun `l41h detener a un chip que no contesta sale Cancelada y no pide meterla otra vez`() {
        val lector = lector(vigilanteRapido)
        pax.lecturaDelChip = { lector.detener(a); codigo(RetCode.ICC_RESET_ERR) }
        val vistos = lector.avisosDurante { assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip()) }
        assertFalse("$vistos", AvisoDelLector.MeteOtraVez(a) in vistos)
        assertTrue(lector.sesionDeChip(a))
        assertEquals(1, pax.sondeosDeAmbos().size)
    }

    @Test fun `l41i un chip que no contesta despues de un aviso de NIP termina como hoy`() = corta(RetCode.ICC_RESET_ERR, null)

    /** Inyecta el reloj: cada chip que no contesta y cada consulta lo adelantan, y cada sondeo pide lo que queda. */
    @Test fun `l41j dos veces sin contestar y a la tercera entrega una sola Leida`() {
        noContesta(veces = 2)
        val lector = lector(vigilanteRapido.copy(buzonMs = 1))
        assertEquals(Entrada.CHIP, (lector.cobrarConChip() as ResultadoDeLectura.Leida).lectura.entrada)
        lector.alDia()
        assertEquals("cada sondeo con lo que queda", listOf(30_000L, 27_000L, 24_000L), pax.sondeosDeAmbos())
        assertEquals(1, lector.evidenciasSinTomar().size)
    }

    /**
     * Falla la preparación, o el cierre de antes (se reintenta una vez, sin preparar encima): la venta sigue, como cuando falla en la reserva. Ya no
     * pide meter la tarjeta otra vez, porque nadie la leería; la que metieron por hacerle caso al aviso se ve al cerrar.
     */
    @Test fun `l41k si el contacto no se puede preparar otra vez la venta sigue solo por la antena`() {
        for (noCierra in listOf(false, true)) otraVuelta {
            noContesta()
            if (noCierra) pax.alCerrarIcc = { error("sin icc") } else pax.alPrepararContacto = { if (reloj.ahora() > 0) pax.codigoDeContacto = -1 }
            val lector = lector(vigilanteRapido)
            var alSondear: Pair<AttemptId?, AvisoDelLector>? = null
            pax.sondeo = { alSondear = lector.soloAntena.value to lector.aviso.value; adentro.set(Int.MAX_VALUE); Sondeo.TARJETA }
            val r = lector.cobrarConChip() as ResultadoDeLectura.Leida
            assertEquals(Entrada.SIN_CONTACTO, r.lectura.entrada)
            assertEquals(if (noCierra) Cierre.SIN_ACREDITAR else Cierre.ACREDITADO, r.cierre)
            assertEquals(a to AvisoDelLector.Nada, alSondear)
            assertTrue("sondear 27000" in pax.pasos())
            assertEquals("preparó encima", if (noCierra) 1 else 2, pax.pasosConChip().count { it == "chip:prepararContacto 2550" })
            hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
            adentro.set(0)
            hasta(lector.aviso, AvisoDelLector.Nada)
        }
    }

    /** Todo lo que se llama entre el chip que no contestó y el segundo sondeo; lo que también corre en la reserva o en la primera preparación, a la segunda. */
    @Test fun `l41l una llamada que se cuelga antes del segundo sondeo termina leer con Colgada`() {
        val cuelgan = listOf<LectorChipTest.(() -> Unit) -> Unit>(
            { cuelga -> pax.alCerrarIcc = cuelga },
            { cuelga -> pax.ranura = { if (adentro.get() > 0) cuelga(); false } },
            { cuelga -> pax.alPrepararContacto = { if (reloj.ahora() > 0) cuelga() } },
            { cuelga -> pax.alPreparar = { if (reloj.ahora() > 0) cuelga() } },
        )
        for (arma in cuelgan) otraVuelta { seCuelga ->
            noContesta()
            arma(seCuelga)
            val lector = lector(cortos.copy(consultaDeRanuraMs = 2))
            assertTrue(lector.reservarYa(a))
            assertEquals(COLGADA, lector.leerOSigue())
            assertEquals(AvisoDelLector.Nada, lector.aviso.value)
            regresaTarde.countDown()
            lector.alDia()
            lector.sigueCercado()
            assertEquals(1, pax.sondeosDeAmbos().size)
        }
    }

    /** Inyecta dos consultas que lanzan y una que ve la ranura vacía: mientras no se sepa, no se prepara ni se sondea otra vez. */
    @Test fun `l41m una consulta que lanza cuenta como ocupada al esperar a que saquen la tarjeta`() {
        noContesta()
        pax.ranura = { check(adentro.getAndDecrement() <= 0); false }
        val lector = lector(vigilanteRapido)
        assertEquals(Entrada.CHIP, (lector.cobrarConChip() as ResultadoDeLectura.Leida).lectura.entrada)
        assertEquals(
            listOf("chip:cerrarIcc") + List(3) { "chip:ranura" } + "chip:prepararContacto 2550" + "preparar 2550" + "chip:sondearAmbos 29000",
            pax.pasosSinTags().drop(5).take(7),
        )
    }

    /** Inyecta el reloj: quedan 100 ms de la espera, y la consulta que ve la ranura vacía tarda 200 en regresar. */
    @Test fun `l41n una vacia que regresa con la espera ya acabada no prepara otra vez`() {
        pax.lecturaDelChip = { reloj.adelantar(ESPERA - 100); codigo(RetCode.ICC_RESET_ERR) }
        pax.ambos = { pax.ranura = { reloj.adelantar(200); false }; Gano.CHIP }
        val r = lector(vigilanteRapido).cobrarConChip()
        assertEquals("la de la reserva, y ninguna más", 1, pax.pasosConChip().count { it == "chip:prepararContacto 2550" })
        assertEquals(ResultadoDeLectura.Cortada(RetCode.ICC_RESET_ERR, Cierre.ACREDITADO), r)
    }

    // ───────────── De quién es la tarjeta que ya está en la ranura (P7 bis) ─────────────

    /** Sacan la de A al cerrar, y el cierre ve la ranura vacía. */
    @Test fun `l42 la tarjeta que entra despues de ver vacia la ranura es de la venta siguiente`() {
        val lector = alistado()
        pax.ambos = { puesta.set(true); Gano.CHIP }
        pax.alCerrarIcc = { puesta.set(false) }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.alDia()
        puesta.set(true)
        lector.laLeePorChip(b)
    }

    /**
     * Con la de A adentro, B se suelta sin leer y a otra venta la cortan en cuanto sale su aviso: ninguna la vuelve nueva. El vigilante la ve
     * salir, y la que entra después es de la venta que sigue.
     */
    @Test fun `l42b la que dejo la venta anterior es la olvidada hasta que el vigilante la ve salir`() {
        val lector = alistado(vigilanteRapido.copy(buzonMs = 1))
        pax.ambos = { puesta.set(true); Gano.CHIP }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.laDaPorOlvidada(b)
        lector.soltar(b)
        val cortada = AttemptId.nuevo()
        CoroutineScope(Dispatchers.Unconfined).launch {
            lector.aviso.first { it == AvisoDelLector.RetiraLaAnterior(cortada) }
            lector.detener(cortada)
        }
        assertFalse(lector.reservarYa(cortada))
        val siguiente = AttemptId.nuevo()
        lector.laDaPorOlvidada(siguiente)
        lector.soltar(siguiente)
        puesta.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
        puesta.set(true)
        lector.laLeePorChip(AttemptId.nuevo())
    }

    /** La meten mientras gana la antena. En la otra vuelta esa venta no pidió chip: al cerrar ni se consulta la ranura, así que no se sabe. */
    @Test fun `l42c una venta por la antena que acaba con una tarjeta en la ranura la deja como olvidada`() {
        for (chip in listOf(true, false)) otraVuelta {
            val lector = alistado()
            pax.ambos = { puesta.set(true); Gano.ANTENA }
            pax.sondeo = { puesta.set(true); Sondeo.TARJETA }
            assertTrue(lector.reservarYa(a, chip))
            assertEquals(Entrada.SIN_CONTACTO, (lector.leerYa() as ResultadoDeLectura.Leida).lectura.entrada)
            lector.laDaPorOlvidada(b)
        }
    }

    /** Inyecta la consulta del cierre: si lanza, nadie vio salir la de A. */
    @Test fun `l42d si la consulta del cierre lanza la tarjeta que haya es la olvidada`() {
        val lector = alistado()
        pax.ambos = { puesta.set(true); Gano.CHIP }
        pax.alCerrarIcc = { pax.ranura = { error("sin ranura") } }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.alDia()
        pax.ranura = puesta::get
        lector.laDaPorOlvidada(b)
    }

    /** A se suelta con la tarjeta recién metida, y B se corta mientras prepara, ya con ella adentro: a ésa no la leyó nadie. */
    @Test fun `l42e una reserva que no llega a leer no cambia de quien es la tarjeta`() {
        val lector = alistado()
        assertTrue(lector.reservarYa(a))
        puesta.set(true)
        lector.soltar(a)
        pax.alPrepararContacto = { lector.detener(b) }
        assertFalse(lector.reservarYa(b))
        pax.alPrepararContacto = {}
        lector.laLeePorChip(AttemptId.nuevo())
    }

    /** Inyecta el reloj: la consulta lo adelanta. La misma tarjeta, vista a tiempo por la reserva que sigue, es de esa venta y el aviso se va. */
    @Test fun `l42f una consulta de mas de 500 ms con una tarjeta nueva sondea solo la antena y avisa`() {
        val lector = alistado()
        puesta.set(true)
        pax.ranura = { reloj.adelantar(501); puesta.get() }
        lector.laDaPorOlvidada(a)
        lector.soltar(a)
        pax.ranura = { reloj.adelantar(500); puesta.get() }
        lector.laLeePorChip(b)
    }

    /** El contacto falla con la tarjeta de esta venta adentro: va por la antena, y al cerrar se mira la ranura aunque el chip no se armó. */
    @Test fun `l42g la tarjeta de esta venta que no se pudo leer por chip se pide de regreso al cerrar`() {
        val lector = alistado()
        puesta.set(true)
        pax.codigoDeContacto = -1
        assertTrue(lector.reservarYa(a))
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
        assertEquals(Entrada.SIN_CONTACTO, (lector.leerYa() as ResultadoDeLectura.Leida).lectura.entrada)
        lector.alDia()
        assertEquals(AvisoDelLector.RetiraLaTarjeta(a), lector.aviso.value)
    }

    /** La tarjeta de A no se mueve. La PAX dice «vacía» tres veces, nunca dos seguidas: en medio la ve, y la otra vez la consulta lanza. */
    @Test fun `l42h una vacia sola no quita el aviso, y la que sigue adentro es la olvidada`() {
        val lector = conLaDeAAdentro()
        dice.addAll(listOf({ false }, { true }, { false }, { error("sin ranura") }, { false }))
        lector.contestaTodo()
        assertEquals(AvisoDelLector.RetiraLaTarjeta(a), lector.aviso.value)
        lector.laDaPorOlvidada(b)
    }

    /** Con dos seguidas sí salió: la que la ranura ve después la metió el cliente que sigue. */
    @Test fun `l42i dos vacias seguidas quitan el aviso, y la que entra despues es de la venta que sigue`() {
        val lector = conLaDeAAdentro()
        dice.addAll(listOf({ false }, { false }))
        hasta(lector.aviso, AvisoDelLector.Nada)
        lector.laLeePorChip(b)
    }

    /** B se reserva dentro de la vuelta de la primera «vacía»: su consulta va en medio, y ve la tarjeta. */
    @Test fun `l42j una vacia antes y otra despues de una reserva que la ve no son seguidas`() = runBlocking {
        val lector = conLaDeAAdentro()
        dice.addAll(listOf({ launch(Dispatchers.Unconfined) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) }; false }, { true }, { false }))
        lector.contestaTodo()
        assertEquals(AvisoDelLector.RetiraLaAnterior(b), lector.aviso.value)
    }

    /** B cobra por la antena, sin chip: su lectura queda formada dentro de la vuelta de la primera «vacía», y no pregunta por la ranura. */
    @Test fun `l42k una vacia antes y otra despues de una lectura no son seguidas`() = runBlocking {
        val lector = conLaDeAAdentro()
        val cobraB = { check(lector.siguienteFolio(b)); launch(Dispatchers.Unconfined) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }; false }
        dice.addAll(listOf(cobraB, { false }))
        lector.contestaTodo()
        assertEquals(b, lector.informes.value!!.folio)
        assertEquals(AvisoDelLector.RetiraLaTarjeta(a), lector.aviso.value)
    }

    /** B usa la PAX en su propio hilo entre una y otra: la vuelta que toca en ese rato no pregunta. */
    @Test fun `l42l una vacia antes y otra despues de una vuelta que no pregunta no son seguidas`() {
        val lector = conLaDeAAdentro()
        val enLaVuelta = CountDownLatch(1)
        dice.addAll(listOf({ check(lector.siguienteFolio(b, enOtroHilo = true)); enLaVuelta.countDown(); false }, { false }))
        aguanta(enLaVuelta)
        lector.alDia()
        Thread.sleep(2 * vigilanteRapido.consultaDeRanuraMs)
        lector.alDia() // la vuelta que tocaba ya corrió
        lector.soltar(b)
        lector.contestaTodo()
        assertEquals(AvisoDelLector.RetiraLaTarjeta(a), lector.aviso.value)
    }

    /** Inyecta la falla en la consulta de B, que se reserva dentro de la vuelta de la primera «vacía» y se suelta sin leer. */
    @Test fun `l42m una vacia antes y otra despues de una reserva cuya consulta lanza no son seguidas`() = runBlocking {
        val lector = conLaDeAAdentro()
        val reservaB = { launch(Dispatchers.Unconfined) { lector.reservar(b, Operacion.VENTA, IMPORTE, true); lector.soltar(b) }; false }
        dice.addAll(listOf(reservaB, { error("sin ranura") }, { false }))
        lector.contestaTodo()
        assertEquals(AvisoDelLector.RetiraLaTarjeta(a), lector.aviso.value)
    }

    /** Como la medición del laboratorio: lee en su propio hilo y deja la tarjeta adentro. */
    @Test fun `l42n la tarjeta que dejo quien uso la PAX en otro hilo es la olvidada`() {
        val lector = alistado()
        assertTrue(lector.siguienteFolio(a, enOtroHilo = true))
        puesta.set(true)
        lector.soltar(a)
        lector.laDaPorOlvidada(b)
    }

    /** B usa la PAX en su propio hilo y la suelta entre una y otra, sin que en ese rato toque ninguna vuelta. */
    @Test fun `l42o una vacia antes y otra despues de prestar la PAX no son seguidas`() {
        val lector = conLaDeAAdentro()
        dice.addAll(listOf({ check(lector.siguienteFolio(b, enOtroHilo = true)); lector.soltar(b); false }, { false }))
        lector.contestaTodo()
        assertEquals(AvisoDelLector.RetiraLaTarjeta(a), lector.aviso.value)
    }

    /** Sin `alistar`, la primera venta del proceso no sabe de quién es y la da por olvidada (`l9`). Lo del arranque ya no se repite en la reserva. */
    @Test fun `l43 con el lector alistado la tarjeta que entra antes de la primera venta es de esa venta`() {
        pax.ranura = puesta::get
        val lector = lector(buzonCorto, arranque = true)
        lector.alistar()
        lector.alDia()
        assertEquals(ARRANQUE + "chip:ranura", pax.pasosConChip())
        puesta.set(true)
        lector.laLeePorChip(a)
    }

    @Test fun `l43b alistar con una tarjeta adentro no avisa y la primera venta la da por olvidada`() {
        puesta.set(true)
        val lector = alistado()
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
        lector.laDaPorOlvidada(a)
    }

    /** En la otra vuelta el arranque no regresa: `alistar` no espera, y cuando la llamada por fin vuelve, otro `alistar` ya no hace nada. */
    @Test fun `l43c con un dueno o con el lector colgado alistar no llama a la PAX`() {
        for (colgado in listOf(false, true)) otraVuelta { seCuelga ->
            val lector = lector(cortos, arranque = true)
            if (colgado) {
                pax.alIniciar = seCuelga
                lector.alistar()
                assertTrue(lector.quedoColgado())
                regresaTarde.countDown()
                lector.alDia()
                pax.llamadas.clear()
            } else {
                assertTrue(lector.siguienteFolio(a))
            }
            lector.alistar()
            lector.alDia()
            assertEquals("colgado $colgado", emptyList<String>(), pax.pasosConChip())
        }
    }

    /** Inyecta la falla del arranque: no se sabe si la ranura quedó cerrada, así que ni se consulta, y la primera reserva lo reintenta (`l21c`). */
    @Test fun `l43d un arranque que falla al alistar lo reintenta la primera reserva con chip`() {
        pax.alIniciar = { error("sin PAX") }
        val lector = lector(arranque = true)
        lector.alistar()
        lector.alDia()
        assertEquals(ARRANQUE.take(1), pax.pasosConChip())
        pax.alIniciar = {}
        pax.llamadas.clear()
        assertTrue(lector.reservarYa(a))
        assertEquals(ARRANQUE + CHIP_ARMADO, pax.pasosConChip())
    }

    /**
     * N82: la app murió con el teclado del NIP abierto. Es de la PAX y se queda hasta un minuto, y la llamada que lo encuentra no regresa antes:
     * no se sabe cuál del arranque es. Aquí tarda 40 ms con un tramo de 20, contados en el hilo de los plazos; y con ese hilo ocupado, a la
     * venta no la corta ninguno. Así nada depende de qué tan rápida es la máquina.
     */
    @Test fun `l43e el teclado que dejo abierto el proceso anterior no cuelga el lector al alistar`() {
        for (alConsultar in listOf(false, true)) otraVuelta { _ ->
            val lector = lector(buzonCorto.copy(tramoDelKernelMs = 20), arranque = true)
            val plazos = campo(lector, "vigias") as ScheduledExecutorService
            fun tarda() { plazos.schedule({}, 40, TimeUnit.MILLISECONDS).get() }
            pax.alIniciar = { if (!alConsultar) tarda() }
            pax.ranura = { if (alConsultar) tarda(); false }
            lector.alistar()
            lector.alDia()
            assertFalse("al consultar $alConsultar", lector.colgado())
            plazos.execute { regresaTarde.await() }
            pax.ranura = { true }
            lector.laLeePorChip(a)
        }
    }

    // ───────────── A meses: sólo por chip, en todas las vueltas del folio (bloque 3) ─────────────

    @Test fun `msi9 a meses sondea solo la ranura y entrega la Leida de chip`() {
        val lector = lector(buzonCorto)
        assertEquals(Entrada.CHIP, (lector.cobrarConChip(soloChip = true) as ResultadoDeLectura.Leida).lectura.entrada)
        lector.alDia()
        assertEquals(CHIP_ARMADO + "preparar 2550" + "chip:sondearRanura 30000" + "chip:leerChip", pax.pasosConChip().take(5))
        assertEquals("ni la antena ni las dos", listOf("chip:sondearRanura 30000"), pax.sondeos())
    }

    /** Aquí nadie ha visto vacía la ranura. Al sacar esa tarjeta, el vigilante quita el aviso y la venta que sigue ya arma el chip. */
    @Test fun `msi10 a meses con la olvidada la reserva dice no, avisa y deja libre el lector`() {
        puesta.set(true)
        pax.ranura = puesta::get
        val lector = lector(vigilanteRapido)
        assertFalse(lector.reservarYa(a, soloChip = true))
        assertEquals(AvisoDelLector.RetiraLaAnterior(a), lector.aviso.value)
        assertNull(lector.soloAntena.value)
        assertEquals("soltar tras el «no» no hace nada", Cierre.NO_SE_ABRIO, lector.soltar(a))
        puesta.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
        assertTrue("sólo miró la ranura", pax.pasosConChip().all { it == "chip:ranura" })
        pax.llamadas.clear()
        assertTrue("la siguiente a meses sí arma", lector.reservarYa(b, soloChip = true))
        assertEquals(CHIP_ARMADO, pax.pasosConChip())
    }

    /** Candado: el «no» es para la olvidada, no para toda ranura ocupada. */
    @Test fun `msi11 a meses la tarjeta que entro con la ranura ya vista vacia se arma y se lee`() {
        val lector = alistado()
        puesta.set(true)
        lector.laLeePorChip(a, soloChip = true)
        lector.alDia()
        assertEquals("una sola Leida", 1, lector.evidenciasSinTomar().size)
    }

    /**
     * Los pasos exactos de la reserva por cada causa: ni un sondeo, y lo que alcanzó a preparar queda cerrado. En la última, el contacto que no
     * cerró es el de la venta anterior.
     */
    @Test fun `msi12 a meses lo que no deja armar la ranura contesta no`() {
        val preparadoYCerrado = ARRANQUE + CHIP_ARMADO + "chip:cerrarIcc"
        val causas = listOf<Triple<String, LectorChipTest.(LectorPax) -> Unit, List<String>>>(
            Triple("el arranque lanza", { pax.alIniciar = { error("sin PAX") } }, ARRANQUE.take(1)),
            Triple("la consulta lanza", { pax.ranura = { error("sin ranura") } }, ARRANQUE + "chip:ranura"),
            Triple("la consulta tarda 501 ms", { pax.ranura = { reloj.adelantar(501); false } }, ARRANQUE + "chip:ranura"),
            Triple("el contacto contesta -1", { pax.codigoDeContacto = -1 }, preparadoYCerrado),
            Triple("el contacto lanza", { pax.alPrepararContacto = { error("sin contacto") } }, preparadoYCerrado),
            Triple(
                "el cierre pendiente vuelve a fallar",
                { l -> check(l.reservarYa(b)); pax.alCerrarIcc = { error("sin icc") }; l.soltar(b); l.alDia(); pax.llamadas.clear() },
                listOf("chip:cerrarIcc"),
            ),
        )
        for ((causa, arma, pasos) in causas) otraVuelta {
            val lector = lector(arranque = true)
            arma(lector)
            assertFalse(causa, lector.reservarYa(a, soloChip = true))
            assertNull(causa, lector.soloAntena.value)
            assertEquals(causa, pasos, pax.pasosConChip())
            assertTrue("$causa: el lector quedó libre", lector.siguienteFolio(AttemptId.nuevo()))
        }
    }

    @Test fun `msi13 a meses sin chip o sin venta la reserva dice no sin tocar la PAX`() {
        for ((chip, operacion) in listOf(false to Operacion.VENTA, true to Operacion.CANCELACION)) {
            val lector = lector(arranque = true)
            assertFalse("$operacion", lector.reservarYa(a, chip, operacion, soloChip = true))
            lector.alDia()
            assertEquals("$operacion", emptyList<String>(), pax.llamadas)
            assertTrue("$operacion: el lector sigue libre", lector.siguienteFolio(b))
        }
    }

    /** Como `l41`: la segunda vuelta de la misma venta tampoco mira la antena. */
    @Test fun `msi14 a meses el chip que no contesto se sondea otra vez solo en la ranura y con lo que quedaba`() {
        noContesta()
        val lector = lector(vigilanteRapido.copy(buzonMs = 1))
        assertEquals(Entrada.CHIP, (lector.cobrarConChip(soloChip = true) as ResultadoDeLectura.Leida).lectura.entrada)
        lector.alDia()
        assertEquals(listOf("chip:sondearRanura 30000", "chip:sondearRanura 27000"), pax.sondeos())
        assertEquals("una sola Leida", 1, lector.evidenciasSinTomar().size)
    }

    /** La pareja de `l41k`, que de contado sigue por la antena: falla la segunda preparación, o el cierre de antes. */
    @Test fun `msi15 a meses si no se puede preparar otra vez termina sin abrir la antena`() {
        for (noCierra in listOf(false, true)) otraVuelta {
            noContesta()
            if (noCierra) {
                pax.alCerrarIcc = { error("sin icc") }
            } else {
                pax.alPrepararContacto = { if (reloj.ahora() > 0) pax.codigoDeContacto = RetCode.ICC_CMD_ERR }
            }
            val lector = lector(vigilanteRapido)
            var alCerrar: Pair<AttemptId?, AvisoDelLector>? = null
            pax.alCerrar = { alCerrar = lector.soloAntena.value to lector.aviso.value }
            val cierre = if (noCierra) Cierre.SIN_ACREDITAR else Cierre.ACREDITADO
            assertEquals(ResultadoDeLectura.Cortada(RetCode.ICC_RESET_ERR, cierre), lector.cobrarConChip(soloChip = true))
            assertEquals("ni anuncia la antena ni pide meterla otra vez", null to AvisoDelLector.Nada, alCerrar)
            assertEquals("no cierra $noCierra", listOf("chip:sondearRanura 30000"), pax.sondeos())
            assertFalse("kernel" in pax.pasos())
            assertTrue("el lector quedó libre", lector.siguienteFolio(b))
        }
    }

    /** Candado: la orden cae en la segunda preparación del contacto, que además falla, y manda ella (como en `l41g`). */
    @Test fun `msi16 a meses detener mientras se prepara otra vez sale Cancelada`() {
        noContesta()
        val lector = lector(vigilanteRapido)
        pax.alPrepararContacto = { if (reloj.ahora() > 0) { lector.detener(a); pax.codigoDeContacto = -1 } }
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip(soloChip = true))
        assertEquals("un solo sondeo", 1, pax.sondeos().size)
        assertTrue("el lector quedó libre", lector.siguienteFolio(b))
    }

    // ───────────── El chip: detener en cada fase ─────────────

    /** Detiene el sondeo de las dos hasta que la parada lo despierta. */
    @Test fun `l12 detener en el sondeo para con el ayudante y sale Cancelada`() {
        val enSondeo = CountDownLatch(1)
        pax.ambos = { enSondeo.countDown(); aguanta(pax.parado); Gano.PARADO }
        detenerCon(enSondeo) { lector, _ -> lector.detener(a) }
        assertEquals(listOf("preparar 2550", "chip:sondearAmbos 30000", "pararSondeo") + CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(2))
    }

    /** Detiene el sondeo con un latch: el chip gana justo después de la orden. No se lee, y la sesión de chip no nace. */
    @Test fun `l12b el chip que gana despues de detener no se lee`() {
        val enSondeo = CountDownLatch(1)
        pax.ambos = { enSondeo.countDown(); aguanta(pax.parado); Gano.CHIP }
        val lector = detenerCon(enSondeo) { lector, _ -> lector.detener(a) }
        assertFalse("chip:leerChip" in pax.pasosConChip())
        assertFalse(lector.sesionDeChip(a))
    }

    /**
     * Detiene al kernel con el teclado abierto. La PAX de mentira ignora el primer `cancelInput` (cayó antes de que el teclado abriera):
     * sólo la segunda orden lo despierta, y llega por los dos caminos (otro `detener`, o el motor que deja de esperar).
     */
    @Test fun `l13 detener con el teclado abierto llama cancelarNip y el siguiente aviso regresa EMV_USER_CANCEL`() {
        for ((caso, segunda) in ordenes) {
            pax.llamadas.clear()
            val abierto = CountDownLatch(1)
            val perdida = CountDownLatch(1)
            val obedecida = CountDownLatch(1)
            val respuestas = mutableListOf<Int>()
            pax.alCancelarNip = { if (perdida.count > 0) perdida.countDown() else obedecida.countDown() }
            pax.lecturaDelChip = { o ->
                respuestas += o.pideNip()
                abierto.countDown()
                aguanta(obedecida)
                respuestas += o.pideNip()
                PIDE_BANCO // aunque el kernel diga que todo salió bien, una venta detenida no entrega lectura
            }
            detenerCon(abierto) { lector, leyendo ->
                lector.detener(a)
                aguanta(perdida)
                segunda(lector, leyendo)
            }
            assertEquals(caso, listOf(RetCode.EMV_OK, RetCode.EMV_USER_CANCEL), respuestas)
            assertEquals(caso, listOf("chip:leerChip", "chip:cancelarNip", "chip:cancelarNip") + CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(4))
        }
    }

    /** Detiene al kernel leyendo, antes de pedir el NIP: no hay nada nativo que parar, y la marca contesta el aviso que sigue. */
    @Test fun `l13b detener leyendo no llama nada nativo y el siguiente aviso regresa EMV_USER_CANCEL`() {
        for ((caso, orden) in ordenes) for (pideNip in listOf(true, false)) {
            pax.llamadas.clear()
            val leyendo = CountDownLatch(1)
            val seguir = CountDownLatch(1)
            val respuestas = mutableListOf<Int>()
            pax.lecturaDelChip = { o ->
                leyendo.countDown()
                aguanta(seguir)
                if (pideNip) respuestas += o.pideNip()
                PIDE_BANCO
            }
            detenerCon(leyendo) { lector, espera -> orden(lector, espera); lector.detener(a); seguir.countDown() }
            assertEquals(caso, if (pideNip) listOf(RetCode.EMV_USER_CANCEL) else emptyList(), respuestas)
            assertEquals(caso, listOf("chip:leerChip") + CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(4))
        }
    }

    /** Inyecta la orden dentro de un `getTlv`, con la primera generación ya terminada bien: todavía no es `LEIDA`, así que gana. */
    @Test fun `l13c detener mientras se leen los tags del chip sale Cancelada`() {
        val lector = lector(buzonCorto)
        pax.tagsDelChip = object : Map<Int, ByteArray> by MASTERCARD_CON_NIP {
            override fun get(key: Int): ByteArray? = MASTERCARD_CON_NIP[key].also { if (key == 0x84) lector.detener(a) }
        }
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
        assertEquals(Causa.DETENIDA, lector.informes.value!!.causa)
    }

    /** El buzón detiene el guion en `LEIDA`; la segunda orden cae dentro del cierre de la ranura. Ninguna toca lo ya entregado. */
    @Test fun `l14 detener tras LEIDA no hace nada`() {
        val lector = lector()
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.enElBuzon()
        lector.detener(a)
        assertEquals("ni una parada ni un cierre", listOf("chip:leerChip", "chip:ranura"), pax.pasosSinTags().drop(4))
        pax.alCerrarIcc = { lector.detener(a) }
        lector.dejar(a, RespuestaDelBanco.SinRespuesta)
        lector.alDia()
        assertEquals(CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(6))
        assertEquals(Causa.LEIDA, lector.informes.value!!.causa)
        assertEquals(Cierre.ACREDITADO, lector.soltar(a))
    }

    /**
     * Inyecta la cancelación de quien espera dentro del cierre de la ranura, con la `Leida` ya entregada y su corrutina sin correr. La lectura
     * se detiene hasta que `leer` ya se suspendió: si entregara antes, el `async` terminaría normal y no habría qué cancelar.
     */
    @Test fun `l14c el motor que se cancela durante el cierre de una Leida no cambia su informe`() = runBlocking {
        val lector = lector(buzonCorto)
        assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
        val espera = AtomicReference<Deferred<ResultadoDeLectura>?>(null)
        val lista = CountDownLatch(1)
        pax.lecturaDelChip = { aguanta(lista); PIDE_BANCO }
        pax.alCerrarIcc = { espera.get()!!.cancel() }
        espera.set(async(start = CoroutineStart.UNDISPATCHED) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) })
        lista.countDown()
        lector.alDia()
        assertTrue(espera.get()!!.isCancelled)
        assertEquals(Causa.LEIDA, lector.informes.value!!.causa)
        assertEquals(Cierre.ACREDITADO, lector.soltar(a))
    }

    @Test fun `l14b sesionDeChip es true desde que gana el chip y sigue true al terminar, y false con antena`() {
        val lector = lector(buzonCorto)
        val vistas = mutableListOf<Boolean>()
        pax.ambos = { vistas += lector.sesionDeChip(a); Gano.CHIP }
        pax.lecturaDelChip = { vistas += lector.sesionDeChip(a); PIDE_BANCO }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.alDia()
        assertEquals(listOf(false, true), vistas)
        assertTrue(lector.sesionDeChip(a))
        pax.ambos = { Gano.ANTENA }
        assertTrue(lector.cobrarConChip(b) is ResultadoDeLectura.Leida)
        assertFalse(lector.sesionDeChip(b))
    }

    /** El buzón detiene a A en `LEIDA` con B ya formada: nada de B toca la PAX hasta que A cerró y miró su ranura. */
    @Test fun `l14d la reserva siguiente espera a que el chip cierre`() = runBlocking {
        val lector = lector()
        assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
        assertTrue(lector.leer(Operacion.VENTA, IMPORTE, ESPERA) is ResultadoDeLectura.Leida)
        lector.enElBuzon()
        val deB = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) }
        assertTrue(deB.isActive)
        lector.dejar(a, RespuestaDelBanco.SinRespuesta)
        assertTrue(withTimeout(TOPE) { deB.await() })
        assertEquals(CIERRE_CON_CHIP + "chip:ranura" + CHIP_ARMADO, pax.pasosSinTags().drop(6))
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
    }

    // ───────────── El aviso durante la venta y al terminar ─────────────

    /** Un colector directo ve cada valor en el mismo hilo que lo pone: entre que gana el chip y la `Leida` nunca hay `Nada`. */
    @Test fun `l37 desde que gana el chip el aviso es NoRetiresLaTarjeta, con el NIP pasa por PideNip y vuelve al regresar leerChip`() {
        tarjetaAdentro()
        val lector = lector()
        val noRetires = AvisoDelLector.NoRetiresLaTarjeta(a)
        val vistos = lector.avisosDurante {
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            assertEquals(noRetires, lector.aviso.value)
            lector.dejar(a, RespuestaDelBanco.SinRespuesta)
            lector.alDia()
        }
        assertEquals(listOf(AvisoDelLector.Nada, noRetires, AvisoDelLector.PideNip(a, 1), noRetires, AvisoDelLector.RetiraLaTarjeta(a)), vistos)
    }

    @Test fun `l37b antena con el chip armado nunca publica PideNip ni NoRetiresLaTarjeta`() {
        pax.ambos = { Gano.ANTENA }
        val lector = lector()
        val vistos = lector.avisosDurante {
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            lector.alDia()
        }
        assertEquals(listOf<AvisoDelLector>(AvisoDelLector.Nada), vistos)
    }

    /** Inyecta la ranura: vacía en la reserva, ocupada desde que el kernel lee, y vacía cuando la prueba retira la tarjeta. */
    @Test fun `l22b tecla roja con la tarjeta puesta avisa RetiraLaTarjeta y lo limpia al vaciarse la ranura`() {
        val ocupada = AtomicBoolean()
        pax.ranura = ocupada::get
        pax.lecturaDelChip = { o -> ocupada.set(true); o.pideNip(); codigo(RetCode.EMV_USER_CANCEL) }
        val lector = lector(vigilanteRapido)
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
        hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
        ocupada.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
    }

    /** Inyecta la consulta final: si lanza no se sabe, y no queda pegado un aviso que nadie quitaría. */
    @Test fun `l22d la consulta final que lanza deja el aviso en Nada`() {
        val lector = lector(buzonCorto)
        pax.lecturaDelChip = { pax.ranura = { error("sin ranura") }; PIDE_BANCO }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.alDia()
        assertEquals("chip:ranura", pax.pasosConChip().last())
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
    }

    /** Inyecta la ranura: la tarjeta de A sigue puesta cuando se reserva B. */
    @Test fun `l23 una reserva nueva con la ranura ocupada cambia el aviso a RetiraLaAnterior y el vigilante sigue`() {
        val ocupada = AtomicBoolean()
        pax.ranura = ocupada::get
        pax.lecturaDelChip = { ocupada.set(true); codigo(RetCode.EMV_USER_CANCEL) }
        val lector = lector(vigilanteRapido)
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
        hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
        assertTrue(lector.reservarYa(b))
        assertEquals(AvisoDelLector.RetiraLaAnterior(b), lector.aviso.value)
        assertEquals(b, lector.soloAntena.value)
        ocupada.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
    }

    /** Inyecta la ranura: la tarjeta anterior sigue puesta durante todo el cobro por antena. */
    @Test fun `l23b cobro por antena con la tarjeta anterior puesta, al retirarla el aviso queda en Nada`() {
        val ocupada = AtomicBoolean(true)
        pax.ranura = ocupada::get
        val lector = lector(vigilanteRapido)
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
        ocupada.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
    }

    /** La consulta del final es la que decide el aviso de retiro; va después de entregar. */
    @Test fun `l23c antena con el chip armado recorre los pasos de hoy`() {
        pax.ambos = { Gano.ANTENA }
        val lector = lector()
        val r = lector.cobrarConChip() as ResultadoDeLectura.Leida
        assertEquals(Cierre.ACREDITADO, r.cierre)
        assertEquals(Entrada.SIN_CONTACTO, r.lectura.entrada)
        lector.alDia()
        assertEquals(CHIP_ARMADO + "preparar 2550" + "chip:sondearAmbos 30000" + "kernel" + CIERRE_CON_CHIP + "chip:ranura", pax.pasosConChip())
    }

    /** Detiene con un latch la consulta final de A: su venta ya regresó, porque el cobro no espera a la ranura. */
    @Test fun `l23d la consulta final de la ranura no retrasa el resultado`() {
        val seguir = CountDownLatch(1)
        val consultada = AtomicBoolean()
        pax.ambos = { pax.ranura = { seguir.await(1, TimeUnit.SECONDS); consultada.set(true); false }; Gano.ANTENA }
        val lector = lector()
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        assertFalse(consultada.get())
        seguir.countDown()
        lector.alDia()
        assertEquals("chip:ranura", pax.pasosConChip().last())
    }

    // ───────────── El tope de la antena ─────────────

    /** Inyecta el reloj: el kernel lo deja justo antes del tope, y justo en él. */
    @Test fun `l35a antena que termina justo antes de sus 30 s entrega Leida`() = conElKernelTardando(ESPERA - 1, ESPERA) { r, causa ->
        assertTrue(r is ResultadoDeLectura.Leida)
        assertEquals(Causa.LEIDA, causa)
    }

    /** Inyecta el reloj: el kernel lo deja un milisegundo después del tope. */
    @Test fun `l35b antena que termina justo despues de sus 30 s regresa Vencida y nunca Leida`() = conElKernelTardando(ESPERA + 1) { r, causa ->
        assertEquals(ResultadoDeLectura.Vencida(Cierre.ACREDITADO), r)
        assertEquals(Causa.VENCIDA, causa)
    }

    /** Inyecta el reloj con un kernel que falla: un milisegundo antes del tope conserva su código, y uno después sale vencida. */
    @Test fun `l35d antena cuyo kernel falla despues de sus 30 s regresa Vencida y no Cortada`() {
        pax.kernel = codigo(RetCode.EMV_DENIAL)
        conElKernelTardando(ESPERA - 1, ESPERA) { r, causa ->
            assertEquals(ResultadoDeLectura.Cortada(RetCode.EMV_DENIAL, Cierre.ACREDITADO, CausaDelChip.SIN_CONTACTO_NEGADO), r)
            assertEquals(Causa.KERNEL, causa)
        }
        conElKernelTardando(ESPERA + 1) { r, causa ->
            assertEquals(ResultadoDeLectura.Vencida(Cierre.ACREDITADO), r)
            assertEquals(Causa.VENCIDA, causa)
        }
    }

    /** Inyecta el reloj pasado del tope y la orden de detener dentro del kernel, y en otra vuelta dentro del cierre. */
    @Test fun `l35e una antena vencida que detuvieron sale Cancelada`() {
        pax.ambos = { Gano.ANTENA }
        for (kernel in listOf(pax.kernel, codigo(RetCode.EMV_DENIAL))) for (enElCierre in listOf(false, true)) {
            val lector = lector()
            pax.kernel = kernel
            pax.alLeer = { reloj.adelantar(ESPERA + 1); if (!enElCierre) lector.detener(a) }
            pax.alCerrar = { if (enElCierre) lector.detener(a) }
            assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), lector.cobrarConChip())
            assertEquals(Causa.DETENIDA, lector.informes.value!!.causa)
        }
    }

    /**
     * Inyecta el reloj y una excepción, del kernel o de un `getTlv`: en su tope sale el error de siempre; un milisegundo después, vencida,
     * y cancelada si además la detuvieron.
     */
    @Test fun `l35f antena que lanza despues de sus 30 s regresa Vencida y antes conserva su error`() {
        pax.ambos = { Gano.ANTENA }
        pax.tags = object : Map<Int, ByteArray> by VISA {
            override fun get(key: Int): ByteArray? = error("4111111111111111")
        }
        for (enLosTags in listOf(false, true)) for (chip in listOf(true, false)) {
            fun sale(ms: Long, detener: Boolean): Pair<ResultadoDeLectura, Causa> {
                val lector = lector()
                pax.alLeer = { reloj.adelantar(ms); if (detener) lector.detener(a); check(enLosTags) }
                assertTrue(lector.reservarYa(a, chip))
                return lector.leerYa() to lector.informes.value!!.causa
            }
            val caso = "en los tags $enLosTags, chip $chip"
            assertEquals(caso, ResultadoDeLectura.Cortada(SIN_CODIGO, Cierre.ACREDITADO) to Causa.ERROR, sale(ESPERA, detener = false))
            assertEquals(caso, ResultadoDeLectura.Vencida(Cierre.ACREDITADO) to Causa.VENCIDA, sale(ESPERA + 1, detener = false))
            assertEquals(caso, ResultadoDeLectura.Cancelada(Cierre.ACREDITADO) to Causa.DETENIDA, sale(ESPERA + 1, detener = true))
        }
        pax.ambos = { Gano.CHIP }
        pax.lecturaDelChip = { reloj.adelantar(ESPERA + 1); error("el kernel del chip") }
        val lector = lector()
        assertTrue(lector.reservarYa(a))
        assertEquals("al chip no le toca", ResultadoDeLectura.Cortada(SIN_CODIGO, Cierre.ACREDITADO), lector.leerYa())
        assertEquals(Causa.ERROR, lector.informes.value!!.causa)
    }

    /** Inyecta el reloj: al chip no le toca el tope de la antena, porque el cliente puede tardar en teclear. */
    @Test fun `l35c el tope de la antena no corta un chip`() {
        pax.lecturaDelChip = { reloj.adelantar(2 * ESPERA); PIDE_BANCO }
        assertTrue(lector(buzonCorto).cobrarConChip() is ResultadoDeLectura.Leida)
    }

    /** Inyecta el reloj: preparar tarda 2 s, y la tarjeta llega a los 29 s del sondeo (31 desde que se pidió la lectura) o a los 28, los 30 justos. */
    @Test fun `l35g los 30 s de la antena corren desde que se pide la lectura y la preparacion cuenta`() {
        pax.alPreparar = { reloj.adelantar(2_000) }
        for ((ms, causa) in listOf(29_000L to Causa.VENCIDA, 28_000L to Causa.LEIDA)) for (chip in listOf(true, false)) {
            val caso = "$ms ms, chip $chip"
            pax.ambos = { reloj.adelantar(ms); Gano.ANTENA }
            pax.sondeo = { reloj.adelantar(ms); Sondeo.TARJETA }
            val lector = lector()
            assertTrue(lector.reservarYa(a, chip))
            val r = lector.leerYa()
            assertEquals(caso, causa, lector.informes.value!!.causa)
            if (causa == Causa.LEIDA) assertTrue(caso, r is ResultadoDeLectura.Leida) else assertEquals(caso, ResultadoDeLectura.Vencida(Cierre.ACREDITADO), r)
        }
    }

    /** Inyecta el reloj: preparar tarda 2 s. */
    @Test fun `l35h el primer sondeo pide lo que queda de la espera`() {
        pax.alPreparar = { reloj.adelantar(2_000) }
        pax.ambos = { Gano.ANTENA }
        for ((chip, sondeo) in listOf(true to "chip:sondearAmbos 28000", false to "sondear 28000")) {
            pax.llamadas.clear()
            val lector = lector()
            assertTrue(lector.reservarYa(a, chip))
            assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
            assertEquals(sondeo, pax.pasosConChip().single { "sondear" in it })
        }
    }

    /** Inyecta el reloj: preparar se come toda la espera, y con 0 un sondeo no tiene plazo. */
    @Test fun `l35i una preparacion que se acaba la espera sale Vencida sin sondear`() {
        pax.alPreparar = { reloj.adelantar(ESPERA) }
        pax.ambos = { Gano.ANTENA }
        for ((chip, pasos) in listOf(true to CHIP_ARMADO + "preparar 2550" + "chip:cerrarIcc" + "chip:ranura", false to listOf("preparar 2550"))) {
            pax.llamadas.clear()
            val lector = lector()
            assertTrue(lector.reservarYa(a, chip))
            assertEquals("chip $chip", ResultadoDeLectura.Vencida(Cierre.NO_SE_ABRIO), lector.leerYa())
            lector.alDia()
            assertEquals("chip $chip", Causa.VENCIDA, lector.informes.value!!.causa)
            assertEquals("chip $chip", pasos, pax.pasosConChip())
        }
    }

    /** Inyecta el reloj: el kernel termina (bien, o con su código) un milisegundo antes del tope, y el cierre físico lo deja justo en él o uno después. */
    @Test fun `l35j una antena a tiempo cuyo cierre pasa de los 30 s regresa Vencida`() {
        for ((kernel, aTiempo) in listOf(pax.kernel to Causa.LEIDA, codigo(RetCode.EMV_DENIAL) to Causa.KERNEL)) {
            pax.kernel = kernel
            for ((ms, sale) in listOf(1L to aTiempo, 2L to Causa.VENCIDA)) {
                pax.alCerrar = { reloj.adelantar(ms) }
                conElKernelTardando(ESPERA - 1) { r, causa ->
                    assertEquals("un cierre de $ms ms", sale, causa)
                    assertEquals("$r", sale == Causa.VENCIDA, r == ResultadoDeLectura.Vencida(Cierre.ACREDITADO))
                }
            }
        }
    }

    // ───────────── El chip: el buzón y la segunda generación ─────────────

    @Test fun `l1c aprobada corre la segunda generacion y captura COMPLETA OK TC`() {
        tarjetaAdentro()
        val lector = lector()
        assertEquals("COMPLETA|OK:TC", lector.cierraCon(APROBADA))
        assertEquals(listOf("chip:ranura") + SEGUNDA + CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
        assertEquals(Causa.LEIDA, lector.informes.value!!.causa)
    }

    @Test fun `l1d sin respuesta corre la segunda generacion y captura SIN_RESPUESTA CODIGO -11`() {
        tarjetaAdentro()
        pax.segunda = { completadoDe(RetCode.EMV_DENIAL, ACType.AC_AAC, null) }
        assertEquals("SIN_RESPUESTA|CODIGO:-11", lector().cierraCon(RespuestaDelBanco.SinRespuesta))
        assertEquals(1, pax.completadas.size)
    }

    @Test fun `l1f rechazo llega a la segunda generacion y captura COMPLETA con su regreso`() {
        for ((ret, texto) in listOf(RetCode.EMV_OK to "COMPLETA|OK:AAC", RetCode.EMV_DENIAL to "COMPLETA|CODIGO:-11")) {
            tarjetaAdentro()
            pax.segunda = { completadoDe(ret, ACType.AC_AAC, null) }
            assertEquals(texto, lector().cierraCon(RECHAZADA))
        }
        assertEquals(2, pax.completadas.size)
    }

    @Test fun `l1g las tres decisiones pasan el mismo IssuerRspData a la carga y a la segunda generacion`() {
        val decisiones = listOf(
            APROBADA to OnlineResult.ONLINE_APPROVE,
            RECHAZADA to OnlineResult.ONLINE_DENIAL,
            RespuestaDelBanco.SinRespuesta to OnlineResult.ONLINE_FAILED,
        )
        for ((respuesta, enLinea) in decisiones) {
            pax.cargadas.clear()
            pax.completadas.clear()
            tarjetaAdentro()
            lector().cierraCon(respuesta)
            assertEquals("$respuesta", 1, pax.completadas.size)
            assertSame("$respuesta", pax.cargadas.single(), pax.completadas.single())
            assertEquals("$respuesta", enLinea.toInt(), pax.completadas.single().onlineResult.toInt())
        }
    }

    /**
     * Inyecta la ranura (adentro, vacía, adentro) y espera una tercera consulta que no debe llegar: con la marca ya no se mira. El aviso se
     * quita al verla vacía, sin esperar al banco; al cerrar se pide la que volvió a entrar.
     */
    @Test fun `l2 ranura vacia una vez tras LEIDA omite la segunda generacion con RETIRADA aunque vuelva a estar puesta`() {
        val consultas = AtomicInteger()
        val segunda = CountDownLatch(1)
        val tercera = CountDownLatch(1)
        tarjetaAdentro {
            val n = consultas.incrementAndGet()
            if (n == 2) segunda.countDown()
            if (n == 3) tercera.countDown()
            n != 2
        }
        val lector = lector(vigilanteRapido)
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        aguanta(segunda)
        lector.enElBuzon()
        assertEquals("el banco no ha contestado", AvisoDelLector.Nada, lector.aviso.value)
        assertFalse(tercera.await(200, TimeUnit.MILLISECONDS))
        assertEquals(2, consultas.get())
        lector.dejar(a, APROBADA)
        assertEquals("COMPLETA|RETIRADA", lector.textoDe(a))
        hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
        pax.ranura = { false }
        assertEquals(Triple(Causa.LEIDA, Cierre.ACREDITADO, "COMPLETA|RETIRADA"), lector.informes.value!!.run { Triple(causa, cierre, evidencia) })
        assertEquals(0, pax.cargadas.size + pax.completadas.size)
    }

    /** Inyecta la consulta: lanza una vez y después vuelve a ver la tarjeta. No se sabe si la sacaron: el aviso se queda hasta el cierre. */
    @Test fun `l2b consulta que lanza tras LEIDA omite con SIN_ACREDITAR`() {
        val primera = AtomicBoolean(true)
        tarjetaAdentro { check(!primera.getAndSet(false)); true }
        val lector = lector()
        val vistos = lector.avisosDurante { assertEquals("COMPLETA|SIN_ACREDITAR", lector.cierraCon(APROBADA)) }
        assertEquals(listOf(AvisoDelLector.NoRetiresLaTarjeta(a), AvisoDelLector.RetiraLaTarjeta(a)), vistos.takeLast(2))
        assertEquals(0, pax.cargadas.size + pax.completadas.size)
    }

    /** Inyecta la consulta que va pegada a `EMVCompleteTrans`, después de las cargas: vacía, o lanza. */
    @Test fun `l2c consulta pegada sin tarjeta no llama EMVCompleteTrans`() {
        for (vacia in listOf(true, false)) {
            val texto = if (vacia) "COMPLETA|RETIRADA" else "COMPLETA|SIN_ACREDITAR"
            pax.cargadas.clear()
            tarjetaAdentro()
            pax.cargas = { pax.ranura = { check(vacia); false }; Cargas(true, emptyList()) }
            assertEquals(texto, lector().cierraCon(APROBADA))
            assertEquals(texto, 1, pax.cargadas.size)
            assertEquals(texto, 0, pax.completadas.size)
        }
    }

    @Test fun `l2d carga rechazada se anota CARGA_RECHAZADA`() {
        for (entrego91 in listOf(true, false)) { // le gana a SIN_ARPC
            tarjetaAdentro()
            pax.cargas = { Cargas(entrego91, listOf("8A (código 1)")) }
            assertEquals("CARGA_RECHAZADA|OK:TC", lector().cierraCon(APROBADA))
        }
    }

    @Test fun `l2g COMPLETA sin 91 efectivo se anota SIN_ARPC`() {
        tarjetaAdentro()
        pax.cargas = { Cargas(false, emptyList()) }
        assertEquals("SIN_ARPC|OK:TC", lector().cierraCon(APROBADA))
    }

    @Test fun `l2h regreso bien con ARQC u otro criptograma se anota CODIGO y nunca OK`() {
        for (ac in listOf(ACType.AC_ARQC, 99)) {
            tarjetaAdentro()
            pax.segunda = { completadoDe(RetCode.EMV_OK, ac, null) }
            assertEquals("criptograma $ac", "COMPLETA|CODIGO:0", lector().cierraCon(APROBADA))
        }
        tarjetaAdentro()
        pax.segunda = { Completado(codigo(RetCode.EMV_DENIAL), "TC", null, RetCode.EMV_DENIAL) } // un TC que no vale: la llamada falló
        assertEquals("COMPLETA|CODIGO:-11", lector().cierraCon(APROBADA))
    }

    /** Ningún código de PAX pasa de 3 cifras; uno que no cupiera queda en el tope y la evidencia se puede guardar. */
    @Test fun `l2n un codigo nativo de mas de 5 cifras queda en el tope y la evidencia tiene su forma`() {
        for ((ret, texto) in listOf(Int.MIN_VALUE to "COMPLETA|CODIGO:-99999", Int.MAX_VALUE to "COMPLETA|CODIGO:99999")) {
            tarjetaAdentro()
            pax.segunda = { completadoDe(ret, ACType.AC_TC, null) }
            assertEquals(texto, lector().cierraCon(APROBADA))
            assertTrue(EvidenciaDelChip.FORMA.matches(texto))
        }
    }

    /** Inyecta el reloj: las cargas lo adelantan 600 ms, con la tarjeta adentro antes y después. */
    @Test fun `l2e cargas de 600 ms con la ranura ocupada antes y despues omiten con SIN_ACREDITAR`() {
        tarjetaAdentro()
        pax.cargas = { reloj.adelantar(600); Cargas(true, emptyList()) }
        assertEquals("COMPLETA|SIN_ACREDITAR", lector().cierraCon(APROBADA))
        assertEquals(1, pax.cargadas.size)
        assertEquals(0, pax.completadas.size)
    }

    /** Inyecta el reloj: las cargas lo adelantan 10 ms. */
    @Test fun `l2f cargas de 10 ms corren la segunda generacion`() {
        tarjetaAdentro()
        pax.cargas = { reloj.adelantar(10); Cargas(true, emptyList()) }
        assertEquals("COMPLETA|OK:TC", lector().cierraCon(APROBADA))
        assertEquals(1, pax.completadas.size)
    }

    /** Inyecta el reloj dentro de la consulta, que cuenta cuando regresa: la de la espera y, en otra vuelta, la pegada a la llamada. */
    @Test fun `l2i una consulta que tarda 600 ms y da true omite con SIN_ACREDITAR`() {
        for ((lenta, cargadas) in listOf(1 to 0, 2 to 1)) {
            val consultas = AtomicInteger()
            tarjetaAdentro { if (consultas.incrementAndGet() == lenta) reloj.adelantar(600); true }
            assertEquals("consulta $lenta", "COMPLETA|SIN_ACREDITAR", lector().cierraCon(APROBADA))
            assertEquals("consulta $lenta", cargadas, pax.cargadas.size)
            assertEquals("consulta $lenta", 0, pax.completadas.size)
        }
    }

    /** Detiene el guion en el buzón con su primera consulta ya hecha (la otra no toca), y ahí adelanta el reloj. */
    @Test fun `l2j el buzon que llega 600 ms despues del ultimo positivo omite con SIN_ACREDITAR`() {
        tarjetaAdentro()
        val lector = lector()
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.enElBuzon()
        reloj.adelantar(600)
        lector.dejar(a, APROBADA)
        assertEquals("COMPLETA|SIN_ACREDITAR", lector.textoDe(a))
        assertEquals(0, pax.completadas.size)
    }

    @Test fun `l2k retirada o sin acreditar antes del buzon dejan la forma del sobre sin ninguna carga`() {
        val casos = listOf<Triple<() -> Boolean, RespuestaDelBanco, String>>(
            Triple({ false }, APROBADA, "COMPLETA|RETIRADA"),
            Triple({ error("sin ranura") }, RespuestaDelBanco.SinRespuesta, "SIN_RESPUESTA|SIN_ACREDITAR"),
        )
        for ((consulta, respuesta, texto) in casos) {
            tarjetaAdentro(consulta)
            assertEquals(texto, lector().cierraCon(respuesta))
            assertEquals(texto, 0, pax.cargadas.size + pax.completadas.size)
        }
    }

    /** Inyecta el reloj al leer un tag, entre el regreso de `leerChip` y la primera consulta. Lo que tardó el kernel (el NIP) no cuenta. */
    @Test fun `l2l el regreso de leerChip cuenta como el primer positivo`() {
        pax.lecturaDelChip = { reloj.adelantar(60_000); PIDE_BANCO }
        for ((ms, texto) in listOf(0L to "COMPLETA|OK:TC", 600L to "COMPLETA|SIN_ACREDITAR")) {
            tarjetaAdentro()
            pax.tagsDelChip = object : Map<Int, ByteArray> by MASTERCARD_CON_NIP {
                override fun get(key: Int): ByteArray? = MASTERCARD_CON_NIP[key].also { if (key == 0x84) reloj.adelantar(ms) }
            }
            assertEquals(texto, lector().cierraCon(APROBADA))
        }
    }

    /** Inyecta el reloj en las cargas. Los 500 ms justos todavía pasan. */
    @Test fun `l2m 499 ms de regreso a regreso pasa y 501 no`() {
        for ((ms, texto) in listOf(499L to "COMPLETA|OK:TC", 500L to "COMPLETA|OK:TC", 501L to "COMPLETA|SIN_ACREDITAR")) {
            tarjetaAdentro()
            pax.cargas = { reloj.adelantar(ms); Cargas(true, emptyList()) }
            assertEquals("$ms ms", texto, lector().cierraCon(APROBADA))
        }
    }

    /** Inyecta el reloj: cada consulta lo adelanta 400 ms. En total pasan más de 500, pero nunca entre dos regresos seguidos. */
    @Test fun `l2o la ventana se cuenta desde el ultimo regreso positivo y no desde el primero`() {
        tarjetaAdentro { reloj.adelantar(400); true }
        assertEquals("COMPLETA|OK:TC", lector().cierraCon(APROBADA))
    }

    /** Inyecta la falla en las cargas, y en la otra vuelta dentro de la segunda generación: de ésa no se puede decir que no se llamó. */
    @Test fun `l2p una falla antes de la llamada se anota NO_SE_LLAMO y suelta el lector`() {
        for (enLaLlamada in listOf(false, true)) {
            val texto = if (enLaLlamada) "COMPLETA|SIN_ACREDITAR" else "COMPLETA|NO_SE_LLAMO"
            tarjetaAdentro()
            pax.cargas = { check(enLaLlamada); Cargas(true, emptyList()) }
            pax.segunda = { error("sin kernel") }
            val lector = lector()
            assertEquals(texto, lector.cierraCon(APROBADA))
            assertEquals(Causa.LEIDA, lector.informes.value!!.causa)
            assertEquals("sólo la clase", "IllegalStateException", lector.informes.value!!.error)
            assertEquals(Cierre.ACREDITADO, lector.soltar(a))
            assertTrue(lector.siguienteFolio(b))
        }
    }

    /** Inyecta el reloj en quien escucha el aviso, que corre en el hilo del lector: al volver a `NoRetiresLaTarjeta`, ya leído el chip. */
    @Test fun `l2q lo que tarda quien escucha el aviso tras leerChip cuenta en la ventana`() {
        tarjetaAdentro()
        val lector = lector()
        lector.alVolverDelChip { reloj.adelantar(600) }
        assertEquals("COMPLETA|SIN_ACREDITAR", lector.cierraCon(APROBADA))
        assertEquals(0, pax.completadas.size)
    }

    /** El buzón vence solo a los 50 ms, con la tarjeta adentro y con la ranura ya vacía. */
    @Test fun `l16 buzon que no llega en su plazo cierra con OMITIDO_POR_PLAZO sin segunda generacion`() {
        for (adentro in listOf(true, false)) {
            tarjetaAdentro { adentro }
            val lector = lector(sinVigilante.copy(buzonMs = 50))
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            assertEquals("SIN_RESPUESTA|OMITIDO_POR_PLAZO", lector.textoDe(a))
            assertEquals(0, pax.cargadas.size + pax.completadas.size)
        }
    }

    /** Inyecta la respuesta dentro del kernel, antes de `LEIDA`. */
    @Test fun `l18 dejar antes de LEIDA queda en el buzon y la segunda generacion lo usa`() {
        val lector = lector()
        tarjetaAdentro()
        pax.lecturaDelChip = { lector.dejar(a, APROBADA); PIDE_BANCO }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        assertEquals("COMPLETA|OK:TC", lector.textoDe(a))
        lector.alDia()
        assertEquals(SEGUNDA + CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
    }

    /** Inyecta las dos dentro del kernel: las dos llegan antes de que el guion mire el buzón. */
    @Test fun `l19 dejar dos veces conserva la primera`() {
        val lector = lector()
        tarjetaAdentro()
        pax.lecturaDelChip = { lector.dejar(a, APROBADA); lector.dejar(a, RespuestaDelBanco.SinRespuesta); PIDE_BANCO }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        assertEquals("COMPLETA|OK:TC", lector.textoDe(a))
    }

    /** A venció sin respuesta; la suya llega tarde, con el lector libre y con B esperando al banco. */
    @Test fun `l20 dejar a un folio terminado no hace nada`() {
        tarjetaAdentro()
        val lector = lector(sinVigilante.copy(buzonMs = 300))
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        assertEquals("SIN_RESPUESTA|OMITIDO_POR_PLAZO", lector.textoDe(a))
        lector.alDia()
        lector.dejar(a, APROBADA)
        tarjetaAdentro()
        assertTrue(lector.cobrarConChip(b) is ResultadoDeLectura.Leida)
        lector.dejar(a, APROBADA)
        assertEquals("SIN_RESPUESTA|OMITIDO_POR_PLAZO", lector.textoDe(b))
        assertEquals("SIN_RESPUESTA|OMITIDO_POR_PLAZO", lector.textoDe(a))
        assertEquals(0, pax.cargadas.size)
    }

    // ───────────── El chip: la evidencia ─────────────

    /** Detiene el guion en el buzón: la evidencia todavía no existe, y quien la pidió sigue esperando. */
    @Test fun `l20b evidencia espera la de su folio y la regresa sin borrarla`() = runBlocking {
        tarjetaAdentro()
        val lector = lector()
        assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
        assertTrue(lector.leer(Operacion.VENTA, IMPORTE, ESPERA) is ResultadoDeLectura.Leida)
        val espera = async(start = CoroutineStart.UNDISPATCHED) { lector.evidencia(a, TOPE) }
        assertTrue(espera.isActive)
        assertNull(lector.evidencia(a, 0))
        lector.dejar(a, APROBADA)
        val capturada = espera.await()!!
        assertEquals(a, capturada.folio)
        assertEquals("COMPLETA|OK:TC", capturada.evidencia!!.aTexto())
        assertEquals(Cierre.ACREDITADO, capturada.cierre)
        assertEquals(capturada, lector.evidencia(a, 0))
        assertNull("otro folio", lector.evidencia(b, 10))
    }

    @Test fun `l20c evidenciasSinTomar regresa las capturadas sin borrarlas`() {
        val lector = conDosEvidencias()
        repeat(2) { assertEquals(listOf(a, b), lector.evidenciasSinTomar().map { it.folio }) }
        assertEquals(listOf("COMPLETA|OK:TC", "SIN_RESPUESTA|OK:TC"), lector.evidenciasSinTomar().map { it.evidencia!!.aTexto() })
    }

    @Test fun `l20d evidenciaGuardada la borra y ya no sale por ninguno de los dos caminos`() {
        val lector = conDosEvidencias()
        lector.evidenciaGuardada(a)
        assertNull(runBlocking { lector.evidencia(a, 0) })
        assertEquals(listOf(b), lector.evidenciasSinTomar().map { it.folio })
    }

    @Test fun `l28 un chip que termina antes de LEIDA captura solo su cierre`() {
        val cierres = listOf<Pair<() -> Unit, Cierre>>({} to Cierre.ACREDITADO, { error("sin icc") } to Cierre.SIN_ACREDITAR)
        for (lanza in listOf(false, true)) for ((alCerrar, cierre) in cierres) {
            pax.lecturaDelChip = { check(!lanza); codigo(RetCode.EMV_TIME_OUT) }
            pax.alCerrarIcc = alCerrar
            val lector = lector()
            assertEquals(cierre, lector.cobrarConChip().cierre)
            assertEquals("ya está cuando `leer` regresa", EvidenciaCapturada(a, null, cierre), runBlocking { lector.evidencia(a, 0) })
        }
        pax.alCerrarIcc = {}
        pax.ambos = { Gano.ANTENA }
        val lector = lector()
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        assertEquals("una antena no captura nada", emptyList<EvidenciaCapturada>(), lector.evidenciasSinTomar())
    }

    // ───────────── El chip: el aviso hasta el cierre ─────────────

    /** Inyecta la ranura: ocupada desde que gana el chip, y vacía cuando la prueba retira la tarjeta. */
    @Test fun `l22 RetiraLaTarjeta sigue tras el cierre de una Leida y se limpia al vaciarse la ranura`() {
        val ocupada = AtomicBoolean(true)
        tarjetaAdentro(ocupada::get)
        val lector = lector(vigilanteRapido)
        assertEquals("COMPLETA|OK:TC", lector.cierraCon(APROBADA))
        hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
        ocupada.set(false)
        hasta(lector.aviso, AvisoDelLector.Nada)
    }

    /** El aviso se mira dentro de cada llamada; la tarjeta sale, o no, dentro de la segunda generación. */
    @Test fun `l22c con la tarjeta adentro NoRetiresLaTarjeta se queda mientras espera al banco y durante la segunda generacion y solo alCerrar lo cambia`() {
        for ((puesta, final) in listOf(true to AvisoDelLector.RetiraLaTarjeta(a), false to AvisoDelLector.Nada)) {
            tarjetaAdentro()
            val lector = lector()
            val vistos = ConcurrentLinkedQueue<AvisoDelLector>()
            pax.cargas = { vistos += lector.aviso.value; Cargas(true, emptyList()) }
            pax.segunda = { vistos += lector.aviso.value; pax.ranura = { puesta }; completadoDe(RetCode.EMV_OK, ACType.AC_TC, null) }
            pax.alCerrarIcc = { vistos += lector.aviso.value }
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            lector.enElBuzon()
            vistos += lector.aviso.value
            lector.dejar(a, APROBADA)
            lector.alDia()
            assertEquals(List(4) { AvisoDelLector.NoRetiresLaTarjeta(a) }, vistos.toList())
            assertEquals(final, lector.aviso.value)
        }
    }

    // ───────────── La ranura que no se puede cerrar ─────────────

    /** Inyecta la falla de `icc.close` en el cierre del guion, con chip y con antena: no acredita, pero no frena la venta siguiente. */
    @Test fun `l38 un contacto que no cierra sale SIN_ACREDITAR y no frena el cobro sin contacto`() {
        for (gano in listOf(Gano.CHIP, Gano.ANTENA)) {
            pax.ambos = { gano }
            pax.alCerrarIcc = { error("sin icc") }
            val lector = lector(buzonCorto)
            assertEquals(Cierre.SIN_ACREDITAR, lector.cobrarConChip().cierre)
            lector.alDia()
            assertEquals("$gano", Cierre.SIN_ACREDITAR, lector.soltar(a))
            assertEquals(listOf("icc.close"), lector.informes.value!!.fallasDelCierre)
            pax.llamadas.clear()
            assertTrue(lector.reservarYa(b, chip = false))
            assertEquals(Cierre.ACREDITADO, (lector.leerYa() as ResultadoDeLectura.Leida).cierre)
            assertEquals("$gano", ANTENA, pax.pasosConChip())
        }
    }

    /**
     * Inyecta la falla de `icc.close` en cada sitio que cierra el contacto. La reserva con chip que sigue lo reintenta antes de nada: si
     * vuelve a fallar va sólo por antena, sin consultar la ranura ni avisar; la que lo encuentra sano arma el chip como siempre.
     */
    @Test fun `l38b la siguiente venta con chip reintenta el cierre del contacto que fallo`() {
        val sitios = listOf<Pair<String, (LectorPax) -> Unit>>(
            "guion" to { l -> assertTrue(l.cobrarConChip() is ResultadoDeLectura.Leida) },
            "leer ya detenido" to { l ->
                assertTrue(l.reservarYa(a))
                l.detener(a)
                assertEquals(ResultadoDeLectura.Cancelada(Cierre.SIN_ACREDITAR), l.leerYa())
                assertEquals(listOf("icc.close"), l.informes.value!!.fallasDelCierre)
            },
            "soltar" to { l -> assertTrue(l.reservarYa(a)); l.soltar(a) },
            "preparacion cancelada" to { l ->
                pax.alPrepararContacto = { l.detener(a) }
                assertFalse(l.reservarYa(a))
                pax.alPrepararContacto = {}
            },
        )
        for ((sitio, falla) in sitios) {
            pax.alCerrarIcc = { error("sin icc") }
            val lector = lector(buzonCorto)
            falla(lector)
            lector.alDia()
            pax.llamadas.clear()
            assertTrue(sitio, lector.reservarYa(b))
            assertEquals(sitio, listOf("chip:cerrarIcc"), pax.pasosConChip())
            assertEquals(sitio, b, lector.soloAntena.value)
            assertEquals(sitio, AvisoDelLector.Nada, lector.aviso.value)
            assertTrue(sitio, lector.leerYa() is ResultadoDeLectura.Leida)
            assertEquals(sitio, listOf("chip:cerrarIcc") + ANTENA, pax.pasosConChip())
            pax.alCerrarIcc = {}
            pax.llamadas.clear()
            assertTrue(sitio, lector.reservarYa(AttemptId.nuevo()))
            assertEquals(sitio, listOf("chip:cerrarIcc") + CHIP_ARMADO, pax.pasosConChip())
            assertNull(sitio, lector.soloAntena.value)
        }
    }

    // ───────────── El arranque del proceso ─────────────

    @Test fun `l21 la primera reserva con chip del proceso inicia y cierra la ranura antes de consultarla y la segunda no`() {
        val lector = lector(arranque = true)
        assertTrue(lector.reservarYa(b, chip = false))
        lector.soltar(b)
        assertEquals("sin chip no hace falta", emptyList<String>(), pax.pasosConChip())
        assertTrue(lector.reservarYa(a))
        assertEquals(ARRANQUE + CHIP_ARMADO, pax.pasosConChip())
        lector.soltar(a)
        lector.alDia()
        pax.llamadas.clear()
        assertTrue(lector.reservarYa(AttemptId.nuevo()))
        assertEquals(CHIP_ARMADO, pax.pasosConChip())
    }

    /** Cuelga una de las dos llamadas del arranque; en la otra vuelta el folio se suelta mientras tanto, y su `reservar` también contesta. */
    @Test fun `l21b iniciar que no regresa en el arranque deja el lector colgado`() {
        for (alCerrar in listOf(false, true)) for (soltado in listOf(false, true)) otraVuelta { seCuelga ->
            pax.alIniciar = { if (!alCerrar) seCuelga() }
            pax.alCerrarIcc = { if (alCerrar) seCuelga() }
            val lector = lector(cortos, arranque = true)
            val caso = "al cerrar $alCerrar, soltado $soltado"
            runBlocking {
                val reserva = async(Dispatchers.Default) { lector.reservar(a, Operacion.VENTA, IMPORTE, true) }
                if (soltado) {
                    aguanta(colgada)
                    lector.soltar(a)
                }
                assertEquals(caso, false, withTimeoutOrNull(TOPE) { reserva.await() })
                reserva.cancel()
                withTimeoutOrNull(TOPE) { while (!lector.colgado()) delay(1) } // al soltarlo, su `reservar` contesta antes de que venza el vigía
            }
            assertTrue(caso, lector.colgado())
            assertEquals(caso, false, lector.reservarOSigue(b))
            assertEquals(caso, if (alCerrar) ARRANQUE else ARRANQUE.take(1), pax.pasosConChip())
        }
    }

    /** Inyecta la falla del arranque: no se sabe si la ranura quedó cerrada, así que ni se consulta; la venta que sigue lo reintenta. */
    @Test fun `l21c un arranque que falla deja la venta solo por antena y la siguiente con chip lo reintenta`() {
        pax.alIniciar = { error("sin PAX") }
        val lector = lector(arranque = true)
        assertTrue(lector.reservarYa(a))
        assertEquals(a, lector.soloAntena.value)
        assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
        assertEquals(ARRANQUE.take(1) + ANTENA, pax.pasosConChip())
        assertEquals("sólo la clase", "IllegalStateException (arranque)", lector.informes.value!!.error)
        pax.alIniciar = {}
        pax.llamadas.clear()
        assertTrue(lector.reservarYa(b))
        assertEquals(ARRANQUE + CHIP_ARMADO, pax.pasosConChip())
    }

    // ───────────── El vigía: una llamada a la PAX que no regresa ─────────────

    /** Cuelga al kernel del chip, y en la otra vuelta a un `getTlv` ya leído el chip: ninguno entrega. */
    @Test fun `l15 kernel que no regresa en su tramo termina leer con Colgada y deja el lector colgado`() {
        for (enUnTag in listOf(false, true)) otraVuelta { seCuelga ->
            pax.lecturaDelChip = { if (!enUnTag) seCuelga(); PIDE_BANCO }
            pax.tagsDelChip = object : Map<Int, ByteArray> by MASTERCARD_CON_NIP {
                override fun get(key: Int): ByteArray? = MASTERCARD_CON_NIP[key].also { if (enUnTag) seCuelga() }
            }
            val lector = lector(cortos)
            assertFalse(lector.colgado())
            assertTrue(lector.reservarYa(a))
            assertEquals("en un tag $enUnTag", COLGADA, lector.leerOSigue())
            assertTrue(lector.colgado())
        }
    }

    /**
     * El NIP tarda más que el tramo (2 s) y se entrega. Después se cuelga tras dos avisos separados: el plazo de 3 s corre desde
     * el segundo. Con menos tiempo del que se afirma nunca puede salir: una máquina lenta sólo lo alarga.
     */
    @Test fun `l15b el NIP que sigue avisando no vence el tramo y el plazo se rearma desde el ultimo aviso`() {
        pax.lecturaDelChip = { o -> o.pideNip(); Thread.sleep(2_500); PIDE_BANCO }
        val bien = lector(holgados.copy(nipMs = TOPE, buzonMs = 1))
        assertTrue(bien.reservarYa(a))
        assertTrue(bien.leerOSigue() is ResultadoDeLectura.Leida)
        bien.alDia()
        assertFalse(bien.colgado())

        val ultimoAviso = AtomicReference(0L)
        pax.lecturaDelChip = { o ->
            o.pideNip()
            Thread.sleep(300)
            ultimoAviso.set(System.nanoTime())
            o.pideNip()
            seCuelga()
            PIDE_BANCO
        }
        val lector = lector(holgados.copy(nipMs = 3_000))
        assertTrue(lector.reservarYa(a))
        assertEquals(COLGADA, lector.leerOSigue())
        val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - ultimoAviso.get())
        assertTrue("venció a los $ms ms del último aviso", ms >= 3_000)
    }

    /**
     * Inyecta un aviso de NIP cuando `leerChip` ya regresó (al volver a publicarse `NoRetiresLaTarjeta`): no arma un vigía que ya nadie
     * desarmaría. Con el buzón abierto más de ese plazo, el lector sigue vivo.
     */
    @Test fun `l15f un aviso de NIP con el vigia ya desarmado no lo vuelve a armar`() {
        tarjetaAdentro()
        lateinit var oyente: IEmvTransProcessListener
        val avisos = AtomicInteger()
        pax.lecturaDelChip = { o -> oyente = o; o.pideNip(); PIDE_BANCO }
        val lector = lector(holgados)
        lector.alVolverDelChip { oyente.pideNip(); avisos.incrementAndGet() }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.enElBuzon()
        Thread.sleep(holgados.nipMs + 500)
        assertEquals(1, avisos.get())
        assertFalse(lector.colgado())
        lector.dejar(a, APROBADA)
        assertEquals("COMPLETA|OK:TC", lector.textoDe(a))
    }

    /** Cuelga al kernel del chip antes de pedir el NIP y con el teclado abierto; al final lo deja regresar tarde. */
    @Test fun `l15c con el vigia vencido sesionDeChip del folio sigue true y colgado es true`() {
        for (conNip in listOf(false, true)) otraVuelta { seCuelga ->
            pax.lecturaDelChip = { o -> if (conNip) o.pideNip(); seCuelga(); PIDE_BANCO }
            val lector = lector(cortos)
            assertTrue(lector.reservarYa(a))
            assertEquals(COLGADA, lector.leerOSigue())
            assertTrue(lector.colgado())
            assertTrue(lector.sesionDeChip(a))
            regresaTarde.countDown()
            lector.alDia()
            assertTrue(lector.colgado())
            assertTrue(lector.sesionDeChip(a))
        }
    }

    /** Cuelga al kernel con cada aviso de la sesión puesto, y el sondeo de una venta que quedó sólo por antena. Tarde, no reviven. */
    @Test fun `l15d con el vigia vencido el aviso de chip de ese folio pasa a Nada y soloAntena a null`() {
        for (conNip in listOf(false, true)) otraVuelta { seCuelga ->
            lateinit var lector: LectorPax
            val antes = AtomicReference<AvisoDelLector>()
            pax.lecturaDelChip = { o -> if (conNip) o.pideNip(); antes.set(lector.aviso.value); seCuelga(); PIDE_BANCO }
            lector = lector(cortos)
            assertTrue(lector.reservarYa(a))
            assertEquals(COLGADA, lector.leerOSigue())
            assertEquals(if (conNip) AvisoDelLector.PideNip(a, 1) else AvisoDelLector.NoRetiresLaTarjeta(a), antes.get())
            assertEquals(AvisoDelLector.Nada, lector.aviso.value)
            regresaTarde.countDown()
            lector.alDia()
            assertEquals(AvisoDelLector.Nada, lector.aviso.value)
        }
        otraVuelta { seCuelga ->
            pax.codigoDeContacto = -1
            pax.sondeo = { seCuelga(); Sondeo.TARJETA }
            val lector = lector(cortos)
            assertTrue(lector.reservarYa(a))
            assertEquals(a, lector.soloAntena.value)
            assertEquals(COLGADA, lector.leerOSigue(espera = 100))
            assertNull(lector.soloAntena.value)
        }
    }

    /** Todas las llamadas regresan a tiempo y el guion se queda en el buzón más que un tramo: no hay ninguna que pueda vencer. */
    @Test fun `l15e un vigia desarmado nunca vence`() {
        tarjetaAdentro()
        val lector = lector(holgados)
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.enElBuzon()
        Thread.sleep(holgados.tramoDelKernelMs + 500)
        assertFalse(lector.colgado())
        lector.dejar(a, APROBADA)
        assertEquals("COMPLETA|OK:TC", lector.textoDe(a))
    }

    /** Cuelga `EMVCompleteTrans` con la `Leida` ya entregada; al final la deja regresar tarde: ni así hay evidencia. */
    @Test fun `l17 segunda generacion colgada deja el lector colgado y la siguiente reserva contesta false`() {
        tarjetaAdentro()
        pax.segunda = { seCuelga(); completadoDe(RetCode.EMV_OK, ACType.AC_TC, null) }
        val lector = lector(holgados)
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        lector.dejar(a, APROBADA)
        assertTrue(lector.quedoColgado())
        assertEquals(false, lector.reservarOSigue(b))
        regresaTarde.countDown()
        lector.alDia()
        lector.sigueCercado()
    }

    /** Cuelga las cargas, y en la otra vuelta la consulta del buzón: al regresar tarde sólo se cierra, sin esperar los 120 s del banco. */
    @Test fun `l17b una carga o una consulta que regresa tarde no corre la segunda generacion`() {
        for (enLaCarga in listOf(true, false)) otraVuelta { seCuelga ->
            tarjetaAdentro { if (!enLaCarga) seCuelga(); true }
            pax.cargas = { seCuelga(); Cargas(true, emptyList()) }
            val lector = lector(holgados)
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            if (enLaCarga) {
                lector.enElBuzon()
                lector.dejar(a, APROBADA)
            }
            val caso = "en la carga $enLaCarga"
            assertTrue(caso, lector.quedoColgado())
            regresaTarde.countDown()
            lector.alDia()
            val hasta = if (enLaCarga) listOf("chip:leerChip", "chip:ranura", "chip:cargarRespuesta") else listOf("chip:leerChip", "chip:ranura")
            val pasos = pax.pasosSinTags()
            assertEquals(caso, CIERRE_CON_CHIP, pasos.takeLast(3))
            assertEquals(caso, hasta, pasos.drop(4).dropLast(3).distinct())
            lector.sigueCercado()
        }
    }

    /** Cuelga la pregunta de si la tarjeta sigue adentro tras un -2 con el NIP ya pedido: nadie se queda esperando un «se retiró». */
    @Test fun `l17c la consulta que decide si se retiro la tarjeta no regresa y leer termina con Colgada`() {
        tarjetaAdentro { seCuelga(); false }
        pax.lecturaDelChip = { o -> o.pideNip(); codigo(RetCode.ICC_CMD_ERR) }
        val lector = lector(cortos)
        assertEquals(COLGADA, lector.cobrarConChip())
        assertTrue(lector.colgado())
        regresaTarde.countDown()
        lector.alDia()
        lector.sigueCercado()
    }

    /** Cuelga el sondeo: el de las dos, y el de la antena reservada de las dos maneras. No vence antes de su espera más el vigía. */
    @Test fun `l25 sondeo que no regresa termina leer con Colgada a su vigia`() {
        val reservas = listOf<Pair<String, suspend (LectorPax) -> Boolean>>(
            "con chip" to { it.reservar(a, Operacion.VENTA, IMPORTE, true) },
            "sin chip" to { it.reservar(a, Operacion.VENTA, IMPORTE, false) },
            "solo el folio" to { it.reservar(a) },
        )
        for ((caso, reserva) in reservas) otraVuelta { seCuelga ->
            pax.ambos = { seCuelga(); Gano.ANTENA }
            pax.sondeo = { seCuelga(); Sondeo.TARJETA }
            val lector = lector(sinVigilante.copy(vigiaDelSondeoExtraMs = 200))
            assertTrue(caso, runBlocking { reserva(lector) })
            val desde = System.nanoTime()
            assertEquals(caso, COLGADA, lector.leerOSigue(espera = 100))
            assertTrue(caso, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - desde) >= 300)
            assertTrue(caso, lector.colgado())
        }
    }

    /** Cuelga la consulta final de A, ya entregada su venta, con la lectura de B formada detrás: B tampoco se queda esperando, ni sondea. */
    @Test fun `l25b la consulta final de A que no regresa termina la lectura de B con Colgada`() {
        pax.ambos = { pax.ranura = { seCuelga(); false }; Gano.ANTENA }
        val lector = lector(holgados)
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        aguanta(colgada)
        lector.reservarOSigue(b, chip = false) // true, o false si el vigía ya venció
        assertEquals(COLGADA, lector.leerOSigue())
        regresaTarde.countDown()
        lector.alDia()
        assertEquals("la de A", 1, pax.pasosConChip().count { it.startsWith("preparar") })
        assertTrue(lector.colgado())
    }

    /** Cuelga la consulta de la red, que no es de la PAX. No vence antes de su plazo; al regresar tarde, el guion sólo cierra. */
    @Test fun `l25c una consulta de red que no regresa termina leer con Colgada a su plazo`() {
        val sinContestar = object : Red { override fun hayRed(): Boolean { seCuelga(); return true } }
        val lector = LectorPax(pax, sinContestar, cortos, reloj::ahora, ranuraCerradaAlArrancar = true)
        assertTrue(lector.reservarYa(a))
        val desde = System.nanoTime()
        assertEquals(COLGADA, lector.leerOSigue())
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - desde) >= cortos.tramoDelKernelMs)
        assertTrue(lector.colgado())
        assertEquals(false, lector.reservarOSigue(b))
        regresaTarde.countDown()
        lector.alDia()
        assertEquals(CHIP_ARMADO + "preparar 2550" + "chip:cerrarIcc", pax.pasosConChip())
        lector.sigueCercado()
    }

    /** La parada de A tarda 1 s en regresar (menos que su plazo); B espera su turno. Nadie se cuelga. */
    @Test fun `l24 la parada de A no alcanza el sondeo de B`() {
        val enSondeo = CountDownLatch(1)
        val deA = AtomicBoolean(true)
        val primera = AtomicBoolean(true)
        pax.ambos = { if (deA.getAndSet(false)) { enSondeo.countDown(); aguanta(pax.parado); Gano.PARADO } else Gano.ANTENA }
        pax.alPararSondeo = { if (primera.getAndSet(false)) { Thread.sleep(1_000); pax.llamadas += "regreso la parada de A" } }
        val lector = lector()
        runBlocking {
            assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
            val leyendo = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
            aguanta(enSondeo)
            lector.detener(a)
            assertTrue(withTimeout(TOPE) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) })
            assertTrue(withTimeout(TOPE) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) } is ResultadoDeLectura.Leida)
            assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), leyendo.await())
        }
        val pasos = pax.pasosConChip()
        val regreso = pasos.indexOf("regreso la parada de A")
        assertTrue("$pasos", regreso > pasos.indexOf("chip:sondearAmbos 30000"))
        assertTrue("$pasos", pasos.lastIndexOf("chip:sondearAmbos 30000") > regreso)
        assertFalse(lector.colgado())
    }

    /** Cuelga la parada del ayudante, que sí despertó al sondeo. El plazo es por parada y aquí va de 200 ms; el de verdad es 5 s. */
    @Test fun `l24b ayudante que no regresa en 5 s deja el lector colgado`() {
        assertEquals(5_000L, RelojesDelLector().paradaMs)
        val enSondeo = CountDownLatch(1)
        val primera = AtomicBoolean(true)
        pax.sondeo = { enSondeo.countDown(); aguanta(pax.parado); Sondeo.PARADO }
        pax.alPararSondeo = { if (primera.getAndSet(false)) seCuelga() }
        val lector = lector(sinVigilante.copy(paradaMs = 200))
        assertTrue(lector.reservarYa(a, chip = false))
        runBlocking {
            val leyendo = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
            aguanta(enSondeo)
            lector.detener(a)
            assertEquals(COLGADA, withTimeoutOrNull(TOPE) { leyendo.await() })
            leyendo.cancel()
        }
        lector.sigueCercado()
    }

    /**
     * Ninguna de 40 paradas regresa (su ayudante no corre nada). Con una ya vencida el lector está colgado: el guion no espera las otras
     * 39, que a 500 ms cada una pasarían del tope de la prueba.
     */
    @Test fun `l24c con una parada vencida el guion no espera a las demas`() {
        val enSondeo = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        pax.sondeo = { enSondeo.countDown(); aguanta(seguir); Sondeo.PARADO }
        val lector = lector(sinVigilante.copy(paradaMs = 500), paradas = Executor { })
        assertTrue(lector.reservarYa(a, chip = false))
        runBlocking {
            val leyendo = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
            aguanta(enSondeo)
            repeat(40) { lector.detener(a) }
            seguir.countDown()
            assertEquals(COLGADA, withTimeout(TOPE) { leyendo.await() })
        }
        lector.alDia()
        lector.sigueCercado()
    }

    /** Cuelga al kernel de A mientras B ya esperaba su turno; después, todas las maneras de pedir el lector. */
    @Test fun `l26 reservar contesta en menos de 3 s con el lector colgado`() = runBlocking {
        pax.lecturaDelChip = { seCuelga(); PIDE_BANCO }
        val lector = lector(cortos)
        assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
        val deA = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
        aguanta(colgada)
        val deB = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(b) }
        assertEquals("el que ya esperaba", false, withTimeoutOrNull(TOPE) { deB.await() })
        deB.cancel()
        for (folio in listOf(a, b)) {
            assertEquals(false, withTimeoutOrNull(3_000) { lector.reservar(folio) })
            assertEquals(false, withTimeoutOrNull(3_000) { lector.reservar(folio, Operacion.VENTA, IMPORTE, true) })
        }
        assertFalse(lector.siguienteFolio(b))
        deA.cancel()
    }

    /** Cuelga la consulta de la reserva, y en la otra vuelta la preparación del contacto: ésa, al regresar tarde, se cierra. */
    @Test fun `l26b una consulta de la ranura que no regresa en la reserva deja el lector colgado y reservar contesta false`() {
        for (alPreparar in listOf(false, true)) otraVuelta { seCuelga ->
            pax.ranura = { if (!alPreparar) seCuelga(); false }
            pax.alPrepararContacto = { seCuelga() }
            val lector = lector(cortos)
            val caso = "al preparar $alPreparar"
            assertEquals(caso, false, lector.reservarOSigue(a))
            assertTrue(caso, lector.colgado())
            assertNull(caso, lector.soloAntena.value)
            regresaTarde.countDown()
            lector.alDia()
            assertEquals(caso, if (alPreparar) CHIP_ARMADO + "chip:cerrarIcc" else CHIP_ARMADO.take(1), pax.pasosConChip())
            lector.sigueCercado()
        }
    }

    /** Cuelga la vuelta del vigilante del aviso con A ya reservada, y en la otra vuelta con el lector sin dueño. */
    @Test fun `l26c una vuelta del vigilante que no regresa deja el lector colgado y nadie mas lo usa`() {
        for (conDueno in listOf(true, false)) otraVuelta { seCuelga ->
            val consultas = AtomicInteger()
            pax.ranura = { if (consultas.incrementAndGet() > 1) seCuelga(); true }
            val lector = lector(cortos.copy(consultaDeRanuraMs = 2))
            assertTrue(lector.reservarYa(a))
            if (!conDueno) lector.soltar(a)
            assertTrue("con dueño $conDueno", lector.quedoColgado())
            assertEquals(COLGADA, lector.leerOSigue())
            for (folio in listOf(a, b)) assertEquals(false, lector.reservarOSigue(folio, chip = false))
            assertFalse(lector.siguienteFolio(b))
            regresaTarde.countDown()
            lector.alDia()
            Thread.sleep(50) // varias vueltas del vigilante, si siguiera encendido
            lector.alDia()
            assertEquals("ya no consulta", listOf("chip:ranura", "chip:ranura"), pax.pasosConChip())
        }
    }

    /**
     * Cuelga la vuelta del vigilante del aviso de A, ya suelta; la reserva de B se forma detrás y su folio se suelta mientras tanto: la
     * llamada que no regresa no es la suya, y aun así contesta.
     */
    @Test fun `l26d una reserva formada detras de una consulta colgada contesta false al soltar su folio`() {
        val consultas = AtomicInteger()
        pax.ranura = { if (consultas.incrementAndGet() > 1) seCuelga(); true }
        val lector = lector(vigilanteRapido) // con el tramo de verdad: aquí el vigía no es quien contesta
        assertTrue(lector.reservarYa(a))
        lector.soltar(a)
        aguanta(colgada)
        runBlocking {
            val deB = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) }
            assertEquals(Cierre.NO_SE_ABRIO, lector.soltar(b))
            assertEquals(false, withTimeoutOrNull(TOPE) { deB.await() })
            deB.cancel()
        }
        assertFalse(lector.colgado())
    }

    /**
     * Como `l26d`, con un despachador directo: quien espera se reanuda dentro de la llamada que suelta. Ahí, otro hilo debe poder tomar el
     * candado del lector.
     */
    @Test fun `l26e quien espera en reservar se reanuda sin el candado tomado`() {
        val sueltan = listOf<Pair<String, (LectorPax, AttemptId) -> Unit>>(
            "soltar" to { lector, folio -> lector.soltar(folio) },
            "soltarFolio" to { lector, folio -> lector.soltarFolio(folio) },
        )
        for ((caso, suelta) in sueltan) otraVuelta { seCuelga ->
            val consultas = AtomicInteger()
            pax.ranura = { if (consultas.incrementAndGet() > 1) seCuelga(); true }
            val lector = lector(vigilanteRapido)
            assertTrue(lector.reservarYa(a))
            lector.soltar(a)
            aguanta(colgada)
            runBlocking {
                val deB = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                    lector.reservar(b, Operacion.VENTA, IMPORTE, true)
                    thread { lector.sesionDeChip(b) }.also { it.join(2_000) }.isAlive
                }
                suelta(lector, b)
                assertEquals("$caso: el candado seguía tomado", false, withTimeoutOrNull(TOPE) { deB.await() })
                deB.cancel()
            }
        }
    }

    /** B se suelta mientras su `reservar`, con chip y sin él, todavía espera a A. Al soltarse A, el lector queda libre para C. */
    @Test fun `l26f soltar un folio que todavia espera al dueno anterior invalida su reserva`() {
        for (chip in listOf(true, false)) {
            val lector = lector()
            assertTrue(lector.reservarYa(a, chip = false))
            runBlocking {
                val deB = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(b, Operacion.VENTA, IMPORTE, chip) }
                assertEquals("chip $chip", Cierre.NO_SE_ABRIO, lector.soltar(b))
                lector.soltar(a)
                assertEquals("chip $chip", false, withTimeoutOrNull(TOPE) { deB.await() })
                deB.cancel()
            }
            assertEquals("chip $chip: C", true, lector.reservarOSigue(AttemptId.nuevo(), chip))
        }
    }

    /**
     * Cuelga una llamada y la deja regresar tarde con una tarjeta buena: el kernel del chip, el de la antena, y el último paso del cierre
     * con la lectura de la antena ya hecha. El guion sólo cierra lo que le falta, y el lector sigue colgado.
     */
    @Test fun `l27 una lectura tardia de un turno sellado nunca se entrega`() {
        val casos = listOf<Triple<String, PaxDeMentira.(() -> Unit) -> Unit, List<String>>>(
            Triple("chip", { cuelga -> lecturaDelChip = { cuelga(); PIDE_BANCO } }, listOf("chip:leerChip") + CIERRE_CON_CHIP),
            Triple("antena", { cuelga -> ambos = { Gano.ANTENA }; alLeer = cuelga }, listOf("kernel") + CIERRE_CON_CHIP),
            Triple("cierre", { cuelga -> ambos = { Gano.ANTENA }; alCerrar = cuelga }, listOf("kernel") + CIERRE_CON_CHIP),
        )
        for ((caso, arma, pasos) in casos) otraVuelta { seCuelga ->
            pax.arma(seCuelga)
            val lector = lector(cortos)
            assertTrue(lector.reservarYa(a))
            assertEquals(caso, COLGADA, lector.leerOSigue())
            regresaTarde.countDown()
            lector.alDia()
            assertEquals(caso, pasos, pax.pasosSinTags().drop(4))
            lector.sigueCercado()
        }
    }

    // ───────────── Lo que nadie previó ─────────────

    /** Inyecta el reloj: lanza al regresar `prepararContacto`, fuera de lo que la preparación atiende. La venta siguiente tampoco espera. */
    @Test fun `l39 una excepcion inesperada en la reserva contesta false y deja el lector colgado a la vista`() {
        val lanza = AtomicBoolean()
        pax.alPrepararContacto = { lanza.set(true) }
        val lector = lector(ahora = { check(!lanza.get()); reloj.ahora() })
        assertEquals(false, lector.reservarOSigue(a))
        lanza.set(false)
        lector.sigueCercado()
    }

    /** Inyecta el reloj: lanza cuando el guion ya atiende el error del kernel, o sea, fuera de su `try`. */
    @Test fun `l39b una excepcion inesperada en el guion termina leer con Colgada y deja el lector colgado a la vista`() {
        pax.ambos = { Gano.ANTENA }
        for (chip in listOf(true, false)) {
            val lanza = AtomicBoolean()
            pax.alLeer = { lanza.set(true); error("sin kernel") }
            val lector = lector(ahora = { check(!lanza.get()); reloj.ahora() })
            assertTrue(lector.reservarYa(a, chip))
            assertEquals("chip $chip", COLGADA, lector.leerOSigue())
            lanza.set(false)
            lector.sigueCercado()
        }
    }

    /** Inyecta una falla en cada paso que el lector ya atiende: ninguna lo cuelga, y la venta siguiente se reserva. */
    @Test fun `l39c las fallas que ya se atienden no cuelgan el lector`() {
        val fallas = listOf<Pair<String, PaxDeMentira.() -> Unit>>(
            "arranque" to { alIniciar = { error("sin PAX") } },
            "consulta" to { ranura = { error("sin ranura") } },
            "contacto" to { alPrepararContacto = { error("sin contacto") } },
            "cierre del contacto" to { ambos = { Gano.VENCIO }; alCerrarIcc = { error("sin cierre") } },
            "preparar" to { alPreparar = { error("sin kernel") } },
            "kernel de la antena" to { ambos = { Gano.ANTENA }; alLeer = { error("sin kernel") } },
            "kernel del chip" to { lecturaDelChip = { error("sin kernel") } },
        )
        for ((caso, falla) in fallas) otraVuelta {
            pax.falla()
            val lector = lector(arranque = caso != "cierre del contacto") // con arranque, ese cierre ya falla al arrancar
            assertTrue(caso, lector.reservarYa(a))
            lector.leerYa()
            lector.alDia()
            assertFalse(caso, lector.colgado())
            assertEquals(caso, true, lector.reservarOSigue(b))
        }
    }

    /**
     * El kernel es uno por proceso y se queda con el último oyente, que trae a su turno. En la otra vuelta cuelga la segunda generación y la
     * deja regresar tarde: ese turno nunca se suelta, y la respuesta que llega entonces tampoco se queda.
     */
    @Test fun `l40 al terminar el guion no quedan en memoria la respuesta del banco ni quien esperaba la lectura`() {
        for (cuelga in listOf(false, true)) otraVuelta { seCuelga ->
            var oyente: IEmvTransProcessListener? = null
            pax.lecturaDelChip = { o -> oyente = o; PIDE_BANCO }
            val segunda = pax.segunda
            pax.segunda = { rsp -> if (cuelga) seCuelga(); segunda(rsp) }
            tarjetaAdentro()
            val lector = lector(if (cuelga) holgados else sinVigilante)
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            lector.enElBuzon()
            lector.dejar(a, APROBADA)
            if (cuelga) {
                assertTrue(lector.quedoColgado())
                regresaTarde.countDown()
            } else {
                assertEquals("COMPLETA|OK:TC", lector.textoDe(a))
            }
            lector.alDia()
            assertEquals("cuelga $cuelga: la respuesta llegó a la tarjeta", 1, pax.completadas.size)
            val turno = campo(oyente!!, "t")!!
            repeat(2) { vez ->
                assertNull("cuelga $cuelga, vez $vez: el buzón", (campo(turno, "buzon") as AtomicReference<*>).get())
                assertNull("cuelga $cuelga, vez $vez: la continuación", campo(turno, "continuacion"))
                lector.dejar(a, APROBADA) // tarde: no hace nada
            }
            if (!cuelga) assertEquals("COMPLETA|OK:TC", lector.textoDe(a))
        }
    }

    // ───────────── Los tiempos del informe ─────────────

    /** Inyecta el reloj: cada llamada lo adelanta un tanto distinto. Una consulta en el buzón y la pegada a la segunda generación. */
    @Test fun `el informe de un chip trae sus tiempos y su evidencia`() {
        pax.alIniciar = { reloj.adelantar(300) }
        pax.alPrepararContacto = { reloj.adelantar(40) }
        pax.ranura = { reloj.adelantar(4); false }
        val consultas = AtomicInteger()
        pax.ambos = { pax.ranura = { reloj.adelantar(if (consultas.incrementAndGet() == 1) 30 else 7); true }; Gano.CHIP }
        pax.cargas = { reloj.adelantar(5); Cargas(true, emptyList()) }
        val lector = lector(arranque = true)
        assertEquals("COMPLETA|OK:TC", lector.cierraCon(APROBADA))
        val i = lector.informes.value!!
        assertEquals(
            TiemposDelChip(
                reservaMs = 344, consultaInicialMs = 4, preparacionMs = 40, consultas = 2, huecoMaximoMs = 30, cargasMs = 5,
                hastaLaSegundaMs = 12, arranqueMs = 300,
            ),
            i.tiempos,
        )
        assertEquals("COMPLETA|OK:TC", i.evidencia)
    }

    /** El arranque ya se hizo. Sin pedir chip no hay tiempos; con el chip armado y ganando la antena, sólo los de la reserva. */
    @Test fun `una antena con el chip armado trae los tiempos de su reserva y sin chip no trae ninguno`() {
        pax.ambos = { Gano.ANTENA }
        pax.alPrepararContacto = { reloj.adelantar(40) }
        for ((chip, tiempos) in listOf(true to TiemposDelChip(reservaMs = 40, consultaInicialMs = 0, preparacionMs = 40), false to null)) {
            val lector = lector()
            assertTrue(lector.reservarYa(a, chip))
            assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
            lector.alDia()
            assertEquals(tiempos, lector.informes.value!!.tiempos)
            assertNull(lector.informes.value!!.evidencia)
        }
    }

    // ───────────── Privacidad ─────────────

    /** Sin el folio, que es al azar, y sólo valores de 3 bytes o más: uno de 1 byte («00») coincide con cualquier número. */
    @Test fun `privacidad el informe de una venta por chip solo trae numeros de tag`() {
        val lector = lector()
        val avisos = lector.avisosDurante {
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            lector.dejar(a, RespuestaDelBanco.SinRespuesta)
            lector.alDia()
        }
        val textos = (avisos + lector.informes.value!!).map { it.toString().replace(a.valor, "") }
        val valores = pax.tagsDelChip.values.filter { it.size >= 3 }.map { v -> v.joinToString("") { "%02X".format(it) } } + "5555555555554444"
        for (texto in textos) assertEquals(emptyList<String>(), valores.filter { texto.contains(it, ignoreCase = true) })
        assertEquals(pax.tagsDelChip.keys, lector.informes.value!!.tagsPresentes)
    }

    /** Como la de arriba, con lo que mandó el banco y lo que se cargó mal. */
    @Test fun `privacidad la evidencia no trae valores`() {
        pax.cargas = { Cargas(true, listOf("91 (código 1)")) }
        val valores = pax.tagsDelChip.values.filter { it.size >= 3 }.map { v -> v.joinToString("") { "%02X".format(it) } } +
            "5555555555554444" + ARPC_DE_MENTIRA + AUTORIZACION_DE_MENTIRA
        for (respuesta in listOf(APROBADA, RECHAZADA, RespuestaDelBanco.SinRespuesta)) {
            tarjetaAdentro()
            val lector = lector()
            lector.cierraCon(respuesta)
            val texto = lector.evidenciasSinTomar().single().toString().replace(a.valor, "")
            assertEquals(emptyList<String>(), valores.filter { texto.contains(it, ignoreCase = true) })
        }
    }

    // ───────────── Ayudantes ─────────────

    /** Una llamada a la PAX que no regresa hasta que la prueba abra [regresaTarde]. */
    private fun seCuelga() {
        colgada.countDown()
        regresaTarde.await()
    }

    /** Una prueba de varias vueltas que se cuelgan: cada una corre en una clase nueva, con su PAX, sus folios y sus latches. */
    private fun otraVuelta(vuelta: LectorChipTest.(seCuelga: () -> Unit) -> Unit) = LectorChipTest().run {
        try {
            vuelta { seCuelga() }
        } finally {
            soltarLasColgadas()
        }
    }

    /** Null si `leer` no regresa: sin el vigía, la prueba falla en vez de quedarse colgada. */
    private fun LectorPax.leerOSigue(espera: Long = ESPERA) = runBlocking { withTimeoutOrNull(TOPE) { leer(Operacion.VENTA, IMPORTE, espera) } }

    /** Null si `reservar` no regresa, como [leerOSigue]. */
    private fun LectorPax.reservarOSigue(folio: AttemptId, chip: Boolean = true) =
        runBlocking { withTimeoutOrNull(TOPE) { reservar(folio, Operacion.VENTA, IMPORTE, chip) } }

    /** Espera a que el vigía venza; `false` si nunca lo hizo. */
    private fun LectorPax.quedoColgado(): Boolean {
        val tope = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOPE)
        while (!colgado() && System.nanoTime() < tope) Thread.sleep(5)
        return colgado()
    }

    /** Colgado con A adentro: ni informe, ni evidencia, ni lector libre, aunque la llamada ya haya regresado. */
    private fun LectorPax.sigueCercado() {
        assertTrue(colgado())
        assertNull(informes.value)
        assertEquals(emptyList<EvidenciaCapturada>(), evidenciasSinTomar())
        assertEquals(Cierre.SIN_ACREDITAR, soltar(a))
        assertEquals(false, reservarOSigue(b))
        assertEquals(false, reservarOSigue(b, chip = false))
    }

    /** La reserva ve la ranura vacía; desde que el chip gana el sondeo, cada consulta contesta [consulta]. */
    private fun tarjetaAdentro(consulta: () -> Boolean = { true }) {
        pax.ranura = { false }
        pax.ambos = { pax.ranura = consulta; Gano.CHIP }
    }

    /** Cuántas consultas de la ranura todavía ven la tarjeta. */
    private val adentro = AtomicInteger()

    /**
     * La reserva ve la ranura vacía. Las primeras [veces] gana un chip que no contesta (tarda un segundo) y su tarjeta sigue adentro [consultas]
     * consultas, de un segundo cada una; después, [despues].
     */
    private fun noContesta(veces: Int = 1, consultas: Int = 2, codigo: Int = RetCode.ICC_RESET_ERR, despues: () -> Gano = { Gano.CHIP }) {
        var fallas = 0
        val contesta = pax.lecturaDelChip
        pax.ranura = { (adentro.getAndDecrement() > 0).also { if (it) reloj.adelantar(1_000) } }
        pax.ambos = { if (fallas < veces) Gano.CHIP.also { adentro.set(consultas) } else despues() }
        pax.lecturaDelChip = { o -> if (fallas++ < veces) codigo(codigo).also { reloj.adelantar(1_000) } else contesta(o) }
    }

    /** La tarjeta en la ranura, como la mete y la saca la prueba. */
    private val puesta = AtomicBoolean()

    /** Un lector que ya miró la ranura al abrir la app; desde ahí la tarjeta entra y sale con [puesta]. */
    private fun alistado(relojes: RelojesDelLector = buzonCorto): LectorPax {
        pax.ranura = puesta::get
        return lector(relojes).also { it.alistar(); it.alDia() }
    }

    /** Lo que la PAX contesta de la ranura, consulta por consulta, antes de volver a mirar [puesta]. */
    private val dice = ConcurrentLinkedQueue<() -> Boolean>()

    /** A ya se cobró por chip y su tarjeta sigue adentro, con el aviso que se la pide. Desde ahí la PAX contesta lo que diga [dice]. */
    private fun conLaDeAAdentro(): LectorPax {
        val lector = alistado(vigilanteRapido.copy(buzonMs = 1))
        pax.ranura = { (dice.poll() ?: puesta::get)() }
        pax.ambos = { puesta.set(true); Gano.CHIP }
        assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
        hasta(lector.aviso, AvisoDelLector.RetiraLaTarjeta(a))
        return lector
    }

    /** Espera a que la PAX conteste todo lo de [dice], o a que el aviso se quite antes. */
    private fun LectorPax.contestaTodo() {
        runBlocking { withTimeout(TOPE) { while (dice.isNotEmpty() && aviso.value != AvisoDelLector.Nada) delay(1) } }
        alDia()
    }

    /** [folio] se reserva con la tarjeta ya adentro y es suya: el chip se arma sin avisar nada, y la lee. */
    private fun LectorPax.laLeePorChip(folio: AttemptId, soloChip: Boolean = false) {
        pax.llamadas.clear()
        assertTrue(reservarYa(folio, soloChip = soloChip))
        assertEquals(CHIP_ARMADO, pax.pasosConChip())
        assertEquals(AvisoDelLector.Nada, aviso.value)
        assertNull(soloAntena.value)
        assertEquals(Entrada.CHIP, (leerYa() as ResultadoDeLectura.Leida).lectura.entrada)
    }

    /** [folio] se reserva con la tarjeta ya adentro y no es suya: pide que la retiren y va sólo por antena. */
    private fun LectorPax.laDaPorOlvidada(folio: AttemptId) {
        pax.llamadas.clear()
        assertTrue(reservarYa(folio))
        assertFalse("chip:prepararContacto 2550" in pax.pasosConChip())
        assertEquals(AvisoDelLector.RetiraLaAnterior(folio), aviso.value)
        assertEquals(folio, soloAntena.value)
    }

    /** La espera con la que se pidió cada sondeo de las dos. */
    private fun PaxDeMentira.sondeosDeAmbos() = pasosConChip().filter { it.startsWith("chip:sondearAmbos ") }.map { it.substringAfter(' ').toLong() }

    /** Todos los sondeos, con su espera: de la antena, de la ranura o de las dos. */
    private fun PaxDeMentira.sondeos() = pasosConChip().filter { "sondear" in it }

    /** Espera a que el guion se quede detenido en el buzón: lo bloquea su `CountDownLatch`. */
    private fun LectorPax.enElBuzon() {
        val tope = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOPE)
        while (pax.guion?.let(LockSupport::getBlocker)?.javaClass?.enclosingClass != CountDownLatch::class.java) {
            check(System.nanoTime() < tope) { "el guion no espera el buzón" }
            Thread.yield()
        }
    }

    /** La evidencia de [folio] como se guarda, esperándola. */
    private fun LectorPax.textoDe(folio: AttemptId): String? = runBlocking { evidencia(folio, TOPE) }?.evidencia?.aTexto()

    /** Una venta por chip completa: `Leida`, el buzón con [respuesta], su evidencia y el cierre terminado. */
    private fun LectorPax.cierraCon(respuesta: RespuestaDelBanco, folio: AttemptId = a): String? {
        assertTrue(cobrarConChip(folio) is ResultadoDeLectura.Leida)
        enElBuzon()
        dejar(folio, respuesta)
        return textoDe(folio).also { alDia() }
    }

    /** A aprobada y B sin respuesta, en el mismo lector y sin que nadie las guarde. */
    private fun conDosEvidencias(): LectorPax = lector().also {
        tarjetaAdentro()
        it.cierraCon(APROBADA)
        tarjetaAdentro()
        it.cierraCon(RespuestaDelBanco.SinRespuesta, b)
    }

    private fun LectorPax.cobrarConChip(folio: AttemptId = a, soloChip: Boolean = false): ResultadoDeLectura {
        assertTrue(reservarYa(folio, soloChip = soloChip))
        return leerYa()
    }

    private fun IEmvTransProcessListener.pideNip(quedan: Int = 3) = onCardHolderPwd(false, quedan, byteArrayOf(0))

    private fun codigo(n: Int) = Kernel(null, n, null, null)

    /** Sin los `getTlv` del chip. */
    private fun PaxDeMentira.pasosSinTags() = pasosConChip().filter { it != "chip:tag" }

    /** Un chip que regresa [n] sale `Cortada` con [causa], ya cerrado. */
    private fun corta(n: Int, causa: CausaDelChip?, arma: PaxDeMentira.() -> Unit = {}) {
        pax.llamadas.clear()
        pax.arma()
        pax.lecturaDelChip = { o -> o.pideNip(); codigo(n) }
        val lector = lector()
        assertEquals(ResultadoDeLectura.Cortada(n, Cierre.ACREDITADO, causa), lector.cobrarConChip())
        assertEquals(Causa.KERNEL, lector.informes.value!!.causa)
        lector.alDia()
        assertEquals(CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
    }

    /** A en [fase] (la prueba la abre al llegar), y ahí [orden]. Sale `Cancelada` y `DETENIDA`, el lector queda libre y el aviso, en [aviso]. */
    private fun detenerCon(
        fase: CountDownLatch, relojes: RelojesDelLector = sinVigilante, aviso: AvisoDelLector = AvisoDelLector.Nada,
        orden: (LectorPax, Deferred<ResultadoDeLectura>) -> Unit,
    ): LectorPax = runBlocking {
        val lector = lector(relojes)
        assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
        val leyendo = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
        aguanta(fase)
        orden(lector, leyendo)
        leyendo.join()
        lector.alDia()
        if (!leyendo.isCancelled) assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), leyendo.await())
        assertEquals(Causa.DETENIDA, lector.informes.value!!.causa)
        assertEquals(Cierre.ACREDITADO, lector.soltar(a))
        assertEquals(aviso, lector.aviso.value)
        assertTrue(lector.siguienteFolio(b))
        lector
    }

    /** Todos los avisos que se publican mientras corre [prueba], empezando por el vigente. */
    private fun LectorPax.avisosDurante(prueba: () -> Unit): List<AvisoDelLector> {
        val vistos = mutableListOf<AvisoDelLector>()
        runBlocking {
            val colector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { aviso.collect { vistos += it } }
            prueba()
            colector.cancel()
        }
        return vistos
    }

    /** Corre [gancho] en el hilo del lector cuando, ya leído un chip que pidió el NIP, se vuelve a publicar `NoRetiresLaTarjeta`. */
    private fun LectorPax.alVolverDelChip(gancho: () -> Unit) {
        CoroutineScope(Dispatchers.Unconfined).launch {
            aviso.first { it is AvisoDelLector.PideNip }
            aviso.first { it is AvisoDelLector.NoRetiresLaTarjeta }
            gancho()
        }
    }

    /** Una antena por cada tiempo (con el chip armado y sin chip) cuyo kernel termina a esos milisegundos de pedir la lectura. */
    private fun conElKernelTardando(vararg tiempos: Long, afirma: (ResultadoDeLectura, Causa) -> Unit) {
        pax.ambos = { Gano.ANTENA }
        for (ms in tiempos) for (chip in listOf(true, false)) {
            pax.alLeer = { reloj.adelantar(ms) }
            val lector = lector()
            assertTrue(lector.reservarYa(a, chip))
            val r = lector.leerYa()
            lector.alDia()
            afirma(r, lector.informes.value!!.causa)
        }
    }

    /** Espera a que el hilo del lector termine lo que ya tenía formado: desde ahí la lista de llamadas es exacta. */
    private fun LectorPax.alDia() {
        val hilo = LectorPax::class.java.getDeclaredField("hilo").apply { isAccessible = true }.get(this) as ExecutorService
        hilo.submit {}.get(TOPE, TimeUnit.MILLISECONDS)
    }

    /** La reserva de A detenida dentro de `prepararContacto` hasta que la prueba abra `seguir`. */
    private fun conAPreparando(prueba: suspend CoroutineScope.(LectorPax, Deferred<Boolean>, CountDownLatch) -> Unit) = runBlocking {
        val preparando = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        pax.alPrepararContacto = { preparando.countDown(); aguanta(seguir) }
        val lector = lector()
        val deA = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(a, Operacion.VENTA, IMPORTE, true) }
        aguanta(preparando)
        prueba(lector, deA, seguir)
    }

    /**
     * A sondeando, con [ordenes] de detener, y sus paradas en un ejecutor manual: una por orden. [prueba] recibe la cola de paradas, cómo hacer que el sondeo regrese,
     * cómo esperar a que el guion se quede detenido en ESA parada (lo que bloquea a su hilo, sin dormir) y la comprobación de que el lector sigue tomado.
     */
    private fun detenerSondeando(
        ordenes: Int = 1,
        prueba: (ConcurrentLinkedQueue<Runnable>, regresa: () -> Unit, esperando: (Runnable) -> Unit, sigueTomado: (List<String>) -> Unit) -> Unit,
    ) = runBlocking {
        pax.llamadas.clear()
        val paradas = ConcurrentLinkedQueue<Runnable>()
        val enSondeo = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        val hilo = AtomicReference<Thread?>(null)
        pax.sondeo = { enSondeo.countDown(); aguanta(seguir); hilo.set(Thread.currentThread()); Sondeo.PARADO }
        val lector = lector(paradas = Executor { paradas.add(it) })
        assertTrue(lector.reservar(a))
        val leyendo = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
        aguanta(enSondeo)
        repeat(ordenes) { lector.detener(a) }
        assertEquals(ordenes, paradas.size)
        val tope = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOPE)
        prueba(
            paradas,
            { seguir.countDown() },
            { parada ->
                while (hilo.get()?.let(LockSupport::getBlocker) !== parada) {
                    check(System.nanoTime() < tope) { "el guion no espera esa parada" }
                    Thread.yield()
                }
            },
            { pasos ->
                assertEquals(pasos, pax.pasos()) // ni un paso del cierre antes de que la parada termine
                assertFalse(lector.siguienteFolio(b))
                assertEquals(Cierre.SIN_ACREDITAR, lector.soltar(a))
                assertFalse(leyendo.isCompleted)
            },
        )
        assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), withTimeout(TOPE) { leyendo.await() })
        // Una parada por orden, y al final la del cierre.
        assertEquals(listOf("preparar 2550", "sondear 30000") + List(ordenes + 1) { "pararSondeo" } + "cerrarPicc", pax.pasos())
        assertTrue(lector.siguienteFolio(b))
    }

    /** Un campo privado de [de], que ni las pruebas ven. */
    private fun campo(de: Any, nombre: String): Any? = de.javaClass.getDeclaredField(nombre).apply { isAccessible = true }.get(de)

    /** Pone un aviso que en la app sólo pone el guion de otro folio: el lector no deja escribirlo desde fuera. */
    private fun LectorPax.ponerAviso(aviso: AvisoDelLector) {
        @Suppress("UNCHECKED_CAST")
        val escribible = LectorPax::class.java.getDeclaredField("avisoVigente").apply { isAccessible = true }.get(this) as MutableStateFlow<AvisoDelLector>
        escribible.value = aviso
    }

    private companion object {
        const val IMPORTE = 2_550L
        const val ESPERA = 30_000L
        const val TOPE = 10_000L
        val sinVigilante = RelojesDelLector(consultaDeRanuraMs = 600_000)
        val vigilanteRapido = RelojesDelLector(consultaDeRanuraMs = 2)

        /** Con el chip leído, el guion cierra enseguida aunque nadie conteste. */
        val buzonCorto = sinVigilante.copy(buzonMs = 1)

        /** Una llamada a la PAX que no regresa se da por colgada a los 300 ms (con NIP, desde su aviso), y un sondeo, 200 después de su espera. */
        val cortos = sinVigilante.copy(tramoDelKernelMs = 300, nipMs = 300, vigiaDelSondeoExtraMs = 200)

        /** Como [cortos], para las pruebas en las que una parte NO debe vencer: una máquina lenta no la da por colgada. */
        val holgados = sinVigilante.copy(tramoDelKernelMs = 2_000, nipMs = 2_000, vigiaDelSondeoExtraMs = 2_000)
        val COLGADA = ResultadoDeLectura.Colgada(Cierre.SIN_ACREDITAR)

        val PIDE_BANCO = Kernel(null, RetCode.EMV_OK, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_OFFLINE_PIN)

        val APROBADA = RespuestaDelBanco.Aprobada(Presente("00"), Presente(AUTORIZACION_DE_MENTIRA), Presente(ARPC_DE_MENTIRA))
        val RECHAZADA = RespuestaDelBanco.Rechazada(Presente("05"))

        /** Con la respuesta del banco y la tarjeta adentro: carga, última consulta y segunda generación. */
        val SEGUNDA = listOf("chip:cargarRespuesta", "chip:ranura", "chip:segundaGeneracion")

        /** Los pasos de una venta sin contacto, los de la primera prueba de `LectorPaxTest`. */
        val ANTENA = listOf("preparar 2550", "sondear 30000", "kernel", "pararSondeo", "cerrarPicc")

        /** Lo que hace una sola vez la primera reserva con chip del proceso, antes de consultar la ranura. */
        val ARRANQUE = listOf("chip:iniciar", "chip:cerrarIcc")

        /** La reserva que deja el chip armado. */
        val CHIP_ARMADO = listOf("chip:ranura", "chip:prepararContacto 2550")

        /** El chip no contestó al arrancar, o dejó de contestar a media lectura. */
        val NO_CONTESTO = listOf(RetCode.ICC_RESET_ERR, RetCode.ICC_CMD_ERR)

        /** El cierre de un sondeo de las dos, gane quien gane. */
        val CIERRE_CON_CHIP = listOf("pararSondeo", "chip:cerrarIcc", "cerrarPicc")

        /** Lo preparado para A se cierra antes de que empiece la reserva de B. */
        val CERRADO_ANTES_DE_B =
            listOf("chip:ranura", "chip:prepararContacto 2550", "chip:cerrarIcc", "chip:ranura", "chip:prepararContacto 2550")
    }
}
