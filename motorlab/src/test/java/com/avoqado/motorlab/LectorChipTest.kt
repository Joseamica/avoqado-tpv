package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.ResultadoKernel
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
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
import java.util.concurrent.ExecutorService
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

    /** Los dos caminos por los que llega una orden de detener: [LectorPax.detener], o el motor que deja de esperar. */
    private val ordenes = listOf<Pair<String, (LectorPax, Deferred<ResultadoDeLectura>) -> Unit>>(
        "otro detener" to { lector, _ -> lector.detener(a) },
        "el motor deja de esperar" to { _, leyendo -> leyendo.cancel() },
    )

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
        lector.alDia()
        assertEquals(listOf("chip:ranura") + ANTENA + "chip:ranura", pax.pasosConChip())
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
        assertEquals("tarjeta adentro, sin cerrar nada", listOf("preparar 2550", "chip:sondearAmbos 30000", "chip:leerChip"), pax.pasosSinTags().drop(2))
        assertFalse("sigue tomado mientras espera al banco", lector.siguienteFolio(b))
        assertEquals(Cierre.SIN_ACREDITAR, lector.soltar(a))

        lector.dejar(a, RespuestaDelBanco.SinRespuesta)
        lector.alDia()
        assertEquals(CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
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

    @Test fun `l8 retirada a media lectura -2 sale Cortada TARJETA_RETIRADA`() = corta(RetCode.ICC_CMD_ERR, CausaDelChip.TARJETA_RETIRADA)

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
        lector.detener(a)
        assertEquals("ni una parada ni un cierre", "chip:leerChip", pax.pasosSinTags().last())
        pax.alCerrarIcc = { lector.detener(a) }
        lector.dejar(a, RespuestaDelBanco.SinRespuesta)
        lector.alDia()
        assertEquals(CIERRE_CON_CHIP + "chip:ranura", pax.pasosSinTags().drop(5))
        assertEquals(Causa.LEIDA, lector.informes.value!!.causa)
        assertEquals(Cierre.ACREDITADO, lector.soltar(a))
    }

    /** Inyecta la cancelación de quien espera dentro del cierre de la ranura, con la `Leida` ya entregada y su corrutina sin correr. */
    @Test fun `l14c el motor que se cancela durante el cierre de una Leida no cambia su informe`() = runBlocking {
        val lector = lector(buzonCorto)
        assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
        val espera = AtomicReference<Deferred<ResultadoDeLectura>?>(null)
        val lista = CountDownLatch(1)
        pax.alCerrarIcc = { aguanta(lista); espera.get()!!.cancel() }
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
        val deB = async(start = CoroutineStart.UNDISPATCHED) { lector.reservar(b, Operacion.VENTA, IMPORTE, true) }
        assertTrue(deB.isActive)
        lector.dejar(a, RespuestaDelBanco.SinRespuesta)
        assertTrue(withTimeout(TOPE) { deB.await() })
        assertEquals(CIERRE_CON_CHIP + "chip:ranura" + CHIP_ARMADO, pax.pasosSinTags().drop(5))
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
    }

    // ───────────── El aviso durante la venta y al terminar ─────────────

    /** Un colector directo ve cada valor en el mismo hilo que lo pone: entre que gana el chip y la `Leida` nunca hay `Nada`. */
    @Test fun `l37 desde que gana el chip el aviso es NoRetiresLaTarjeta, con el NIP pasa por PideNip y vuelve al regresar leerChip`() {
        val lector = lector()
        val noRetires = AvisoDelLector.NoRetiresLaTarjeta(a)
        val vistos = lector.avisosDurante {
            assertTrue(lector.cobrarConChip() is ResultadoDeLectura.Leida)
            assertEquals(noRetires, lector.aviso.value)
            lector.dejar(a, RespuestaDelBanco.SinRespuesta)
            lector.alDia()
        }
        assertEquals(listOf(AvisoDelLector.Nada, noRetires, AvisoDelLector.PideNip(a, 1), noRetires, AvisoDelLector.Nada), vistos)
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

    /** Inyecta el reloj: la preparación lo adelanta de más (no cuenta) y el kernel lo deja justo antes del tope, y justo en él. */
    @Test fun `l35a antena que termina justo antes de sus 30 s entrega Leida`() = conElKernelTardando(ESPERA - 1, ESPERA) { r, causa ->
        assertTrue(r is ResultadoDeLectura.Leida)
        assertEquals(Causa.LEIDA, causa)
    }

    /** Inyecta el reloj: el kernel lo deja un milisegundo después del tope. */
    @Test fun `l35b antena que termina justo despues de sus 30 s regresa Vencida y nunca Leida`() = conElKernelTardando(ESPERA + 1) { r, causa ->
        assertEquals(ResultadoDeLectura.Vencida(Cierre.ACREDITADO), r)
        assertEquals(Causa.VENCIDA, causa)
    }

    /** Inyecta el reloj: al chip no le toca el tope de la antena, porque el cliente puede tardar en teclear. */
    @Test fun `l35c el tope de la antena no corta un chip`() {
        pax.lecturaDelChip = { reloj.adelantar(2 * ESPERA); PIDE_BANCO }
        assertTrue(lector(buzonCorto).cobrarConChip() is ResultadoDeLectura.Leida)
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

    // ───────────── Ayudantes ─────────────

    private fun LectorPax.cobrarConChip(folio: AttemptId = a): ResultadoDeLectura {
        assertTrue(reservarYa(folio))
        return leerYa()
    }

    private fun IEmvTransProcessListener.pideNip() = onCardHolderPwd(false, 3, byteArrayOf(0))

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

    /** A en [fase] (la prueba la abre al llegar), y ahí [orden]. Sale `Cancelada` y `DETENIDA`, y el lector queda libre. */
    private fun detenerCon(fase: CountDownLatch, orden: (LectorPax, Deferred<ResultadoDeLectura>) -> Unit): LectorPax = runBlocking {
        val lector = lector()
        assertTrue(lector.reservar(a, Operacion.VENTA, IMPORTE, true))
        val leyendo = async(Dispatchers.Default) { lector.leer(Operacion.VENTA, IMPORTE, ESPERA) }
        aguanta(fase)
        orden(lector, leyendo)
        leyendo.join()
        lector.alDia()
        if (!leyendo.isCancelled) assertEquals(ResultadoDeLectura.Cancelada(Cierre.ACREDITADO), leyendo.await())
        assertEquals(Causa.DETENIDA, lector.informes.value!!.causa)
        assertEquals(Cierre.ACREDITADO, lector.soltar(a))
        assertEquals(AvisoDelLector.Nada, lector.aviso.value)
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

    /** Una antena por cada tiempo (con el chip armado y sin chip) cuyo kernel termina a esos milisegundos de empezar el sondeo. */
    private fun conElKernelTardando(vararg tiempos: Long, afirma: (ResultadoDeLectura, Causa) -> Unit) {
        pax.ambos = { Gano.ANTENA }
        pax.alPreparar = { reloj.adelantar(ESPERA) }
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

        val PIDE_BANCO = Kernel(null, RetCode.EMV_OK, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_OFFLINE_PIN)

        /** Los pasos de una venta sin contacto, los de la primera prueba de `LectorPaxTest`. */
        val ANTENA = listOf("preparar 2550", "sondear 30000", "kernel", "pararSondeo", "cerrarPicc")

        /** La reserva que deja el chip armado. */
        val CHIP_ARMADO = listOf("chip:ranura", "chip:prepararContacto 2550")

        /** El cierre de un sondeo de las dos, gane quien gane. */
        val CIERRE_CON_CHIP = listOf("pararSondeo", "chip:cerrarIcc", "cerrarPicc")

        /** Lo preparado para A se cierra antes de que empiece la reserva de B. */
        val CERRADO_ANTES_DE_B =
            listOf("chip:ranura", "chip:prepararContacto 2550", "chip:cerrarIcc", "chip:ranura", "chip:prepararContacto 2550")
    }
}
