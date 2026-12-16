package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/** Bloque 2 (chip con NIP): la reserva con chip, la cancelación y el aviso de la ranura, con una PAX de mentira. Datos SINTÉTICOS. */
class LectorChipTest {

    private val a = AttemptId.nuevo()
    private val b = AttemptId.nuevo()
    private val conRed = object : Red { override fun hayRed() = true }
    private val reloj = RelojFalso()
    private val pax = PaxDeMentira().apply { codigoDeContacto = 0 }

    /** Con [sinVigilante] la primera vuelta cae después de la prueba: así la lista de llamadas es exacta. */
    private fun lector(relojes: RelojesDelLector = sinVigilante, paradas: Executor? = null) =
        if (paradas == null) LectorPax(pax, conRed, relojes, reloj::ahora) else LectorPax(pax, conRed, relojes, reloj::ahora, paradas)

    private fun LectorPax.reservarYa(folio: AttemptId, chip: Boolean = true, operacion: Operacion = Operacion.VENTA) =
        runBlocking { withTimeout(TOPE) { reservar(folio, operacion, IMPORTE, chip) } }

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
        assertEquals(listOf("chip:ranura") + ANTENA, pax.pasosConChip())
    }

    /** Inyecta la ranura: ocupada en la reserva, vacía cuando el folio ya se soltó sin leer. La segunda vuelta vigila que se vuelva a encender. */
    @Test fun `l9b el aviso que nace en la reserva tiene vigilante`() {
        val ocupada = AtomicBoolean()
        pax.ranura = ocupada::get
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

    /** Detiene con un latch la vuelta del vigilante dentro de su consulta, y ahí cambia el aviso; la reserva de B espera a que esa vuelta acabe. */
    @Test fun `l9c el vigilante no pisa un aviso que no es de ranura`() {
        val consultas = AtomicInteger()
        val enLaVuelta = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        pax.ranura = {
            when (consultas.incrementAndGet()) {
                1 -> true
                2 -> { enLaVuelta.countDown(); aguanta(seguir); false }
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

    /** Inyecta el reloj: la consulta lo adelanta. Con 500 ms justos todavía vale. */
    @Test fun `l10 consulta de mas de 500 ms se descarta al regresar y sondea solo la antena sin aviso`() {
        for (ocupada in listOf(false, true)) {
            pax.llamadas.clear()
            pax.ranura = { reloj.adelantar(600); ocupada }
            val lector = lector()
            assertTrue(lector.reservarYa(a))
            assertEquals(AvisoDelLector.Nada, lector.aviso.value)
            assertTrue(lector.leerYa() is ResultadoDeLectura.Leida)
            assertEquals("ocupada $ocupada", listOf("chip:ranura") + ANTENA, pax.pasosConChip())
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
        assertEquals(listOf("chip:ranura", "chip:prepararContacto 2550", "preparar 2550", "chip:cerrarIcc"), pax.pasosConChip())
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

    // ───────────── Ayudantes ─────────────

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

        /** Los pasos de una venta sin contacto, los de la primera prueba de `LectorPaxTest`. */
        val ANTENA = listOf("preparar 2550", "sondear 30000", "kernel", "pararSondeo", "cerrarPicc")

        /** Lo preparado para A se cierra antes de que empiece la reserva de B. */
        val CERRADO_ANTES_DE_B =
            listOf("chip:ranura", "chip:prepararContacto 2550", "chip:cerrarIcc", "chip:ranura", "chip:prepararContacto 2550")
    }
}
