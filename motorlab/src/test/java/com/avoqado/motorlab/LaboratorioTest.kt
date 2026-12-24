package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.SaludDeLaLibreta
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.KernType
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Bloque 4-L · L-d1: el carril con un motor y una libreta de mentira y el `LectorPax` DE VERDAD sobre una PAX de mentira. */
class LaboratorioTest {
    @get:Rule val carpeta = TemporaryFolder()
    private val carril = Executors.newSingleThreadExecutor { Thread(it, "carril") }
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val red = object : Red { override fun hayRed() = true }
    private val pax = PaxQueLee()
    private val motor = MotorDeMentira()
    private val filas = FilasDeMentira()
    private val fabricas = AtomicInteger()
    @Volatile private var fabrica: (Identidad) -> Pair<Motor, Filas> = { motor to filas }
    @Volatile private var enSeco: suspend () -> String = { "seca" }
    private lateinit var historial: HistorialLocal
    private lateinit var lector: LectorPax
    private lateinit var lab: Laboratorio

    @Before fun armarElMundo() {
        historial = HistorialLocal(File(carpeta.root, "historial"))
        lector = LectorPax(pax, red)
        lab = nuevo()
    }

    @After fun cerrar() {
        alcance.cancel()
        carril.shutdownNow()
    }

    private class MotorDeMentira : Motor {
        val llamadas: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var alCobrar: suspend FlowCollector<EventoDeCobro>.(SolicitudDeVenta) -> Unit = { emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null)) }
        @Volatile var alCortar: suspend () -> Unit = {}
        @Volatile var alRecuperar: suspend () -> List<AttemptId> = { emptyList() }
        val tardias = MutableSharedFlow<Pair<AttemptId, EventoDeCobro>>() // sin búfer: `emit` regresa cuando el colector terminó con el anterior
        override val resolucionesTardias: SharedFlow<Pair<AttemptId, EventoDeCobro>> = tardias
        override fun cobrar(s: SolicitudDeVenta): Flow<EventoDeCobro> {
            llamadas += "cobrar" // al LLAMARLO (como el de verdad, sólo arma el `Flow` frío): se ve en qué paso se llamó (E)
            return flow { alCobrar(this, s) }
        }
        override suspend fun cortar(s: SolicitudDeVenta): ResultadoDelCorte {
            llamadas += "cortar"
            alCortar()
            return ResultadoDelCorte.CORTADO
        }
        override suspend fun recuperar(): List<AttemptId> = alRecuperar().also { llamadas += "recuperar" }
        fun cuantas(que: String) = synchronized(llamadas) { llamadas.count { it == que } }
    }

    private class FilasDeMentira : Filas {
        val filas = ConcurrentHashMap<AttemptId, IntentoEntity>()
        val ilegibles: MutableSet<AttemptId> = ConcurrentHashMap.newKeySet()
        override fun buscar(folio: AttemptId): IntentoEntity? = if (folio in ilegibles) throw IllegalStateException("fila ilegible") else filas[folio]
        override fun salud() = SaludDeLaLibreta(0, null, 0, ilegibles.size)
    }

    private class PaxQueLee : Pax {
        val pasos: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var sondeo: () -> Sondeo = { Sondeo.TARJETA }
        val enSondeo = CountDownLatch(1)
        val parado = CountDownLatch(1)
        override fun preparar(importeCentavos: Long, operacion: Operacion): Int = 0
        override fun sondear(esperaMs: Long): Sondeo {
            pasos += "sondear"
            enSondeo.countDown()
            return sondeo()
        }
        override fun pararSondeo() {
            pasos += "pararSondeo"
            parado.countDown()
        }
        override fun leerConElKernel() = Kernel(KernType.KERNTYPE_VIS, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_NO_CVM)
        override fun tag(tag: Int): ByteArray? = TARJETA[tag]
        override fun cerrarPicc() = Unit
    }

    private fun nuevo(
        h: HistorialLocal = historial,
        a: CoroutineScope = alcance,
        ar: ArchivoDeIdentidad = ArchivoDeIdentidad(carpeta.root),
        c: Executor = carril,
    ) = Laboratorio(h, lector, ar, { fabricas.incrementAndGet(); fabrica(it) }, { enSeco() }, a, c, { System.nanoTime() / 1_000_000 })

    private fun <T> espera(b: suspend () -> T): T = runBlocking { withTimeout(10_000) { b() } }
    private fun aguanta(l: CountDownLatch) = check(l.await(10, TimeUnit.SECONDS)) { "prueba colgada" }
    private fun esperar(l: Laboratorio = lab, c: (Situacion) -> Boolean) = espera { l.situacion.first(c) }
    private fun carrilVacio() = aguanta(CountDownLatch(1).also { l -> carril.execute { l.countDown() } })
    private fun armado(l: Laboratorio = lab) {
        l.arrancar()
        esperar(l) { it.motor == EstadoDelMotor.SinIdentidad } // «Guardar» se rechaza mientras se comprueba el archivo
        l.orden(Orden.Guardar("SERIE0099", "4321", ""))
        esperar(l) { it.motor == EstadoDelMotor.Armado }
    }
    private fun cobrarYEsperar(l: Laboratorio = lab): AttemptId {
        l.orden(Orden.Cobrar(2_537))
        carrilVacio()
        esperar(l) { it.trabajo == null }
        return historial.leer().last().folio
    }
    private fun notas(folio: AttemptId) = historial.leer().single { it.folio == folio }.notas.map { it.second }
    private fun libre() = AttemptId.nuevo().let { otro -> lector.siguienteFolio(otro).also { if (it) lector.soltarFolio(otro) } }
    /** Como el motor (H7): reserva el lector por el puerto, lee y, si no leyó, lo suelta. */
    private fun leyendo(): suspend FlowCollector<EventoDeCobro>.(SolicitudDeVenta) -> Unit = { s ->
        check(lector.reservar(s.id))
        try {
            emit(EventoDeCobro.PideTarjeta)
            val r = lector.leer(Operacion.VENTA, s.importeCentavos, 30_000)
            emit(if (r is ResultadoDeLectura.Leida) EventoDeCobro.PorConfirmar(s.importeCentavos) else EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.CANCELADA_EN_LECTOR, null))
        } finally {
            lector.soltar(s.id)
        }
    }
    /** Un laboratorio cuyo trabajo de fondo corre en UN hilo: vaciarlo es una barrera. [armar] = armado antes de la prueba. */
    private fun conHiloLento(armar: Boolean = true, c: Executor = carril, prueba: (Laboratorio, ExecutorService) -> Unit) {
        val hilo = Executors.newSingleThreadExecutor()
        val lento = CoroutineScope(SupervisorJob() + hilo.asCoroutineDispatcher())
        try {
            prueba(nuevo(a = lento, c = c).also { if (armar) armado(it) }, hilo)
        } finally {
            lento.cancel()
            hilo.shutdownNow()
        }
    }

    /** La PAX con un chip adentro; sin dinero: ni el motor ni su libreta se enteran. */
    private fun conChip(relojes: RelojesDelLector = RelojesDelLector(), arma: PaxDeMentira.() -> Unit = {}): PaxDeMentira {
        val pax = PaxDeMentira().apply {
            codigoDeContacto = 0
            ambos = { ranura = { true }; Gano.CHIP }
            arma()
        }
        lector = LectorPax(pax, red, relojes)
        lab = nuevo()
        return pax
    }
    private fun lecturaConChip(cierre: ModoDeCierre = ModoDeCierre.BANCO_NO_CONTESTO, espera: Long = 0): String {
        lab.orden(Orden.LecturaSecaConChip(cierre, espera))
        carrilVacio()
        return esperar { it.trabajo == null }.lecturaSeca!!
    }

    /** La tarjeta de mentira aprueba sólo si le cargaron el ARPC: así cada modo deja una evidencia distinta. */
    @Test fun `s1 la lectura seca con chip deja la respuesta del modo elegido y ensena la evidencia`() {
        val modos = listOf(
            ModoDeCierre.BANCO_NO_CONTESTO to "SIN_RESPUESTA|OK:AAC",
            ModoDeCierre.APROBADO_DE_MENTIRA to "COMPLETA|OK:TC",
            ModoDeCierre.RECHAZO_DE_MENTIRA to "COMPLETA|OK:AAC",
        )
        for ((cierre, evidencia) in modos) {
            conChip { segunda = { rsp -> completadoDe(RetCode.EMV_OK, if (rsp.authData.isEmpty()) ACType.AC_AAC else ACType.AC_TC, null) } }
            val t0 = System.nanoTime()
            val texto = lecturaConChip(cierre, espera = 300)
            assertTrue("esperó al banco", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) >= 300)
            assertTrue(texto, texto.startsWith("Lectura n.º 1\nCon chip · cierre: ${cierre.texto} · espera del banco: 300 ms\n"))
            assertTrue(texto, "Resultado: Leída" in texto && "Entrada: CHIP" in texto && "\nEvidencia: $evidencia\n" in texto)
            assertEquals("guardada", emptyList<Any>(), lector.evidenciasSinTomar())
            assertTrue(libre())
        }
        assertEquals(emptyList<String>(), motor.llamadas)
        assertEquals(emptyList<FolioDelHistorial>(), historial.leer())
    }

    /** El sondeo de mentira sólo termina si lo paran: sin `detener`, la lectura no acaba. Mientras, no se acepta otro trabajo. */
    @Test fun `s2 cancelar con una lectura seca con chip detiene su folio`() {
        val enSondeo = CountDownLatch(1)
        conChip { ambos = { enSondeo.countDown(); aguanta(parado); Gano.PARADO } }
        armado()
        lab.orden(Orden.LecturaSecaConChip(ModoDeCierre.BANCO_NO_CONTESTO, 0))
        aguanta(enSondeo)
        lab.orden(Orden.Cobrar(2_537))
        lab.orden(Orden.LecturaSecaConChip(ModoDeCierre.BANCO_NO_CONTESTO, 0))
        lab.orden(Orden.Cancelar)
        val s = esperar { it.trabajo == null }
        assertTrue(s.lecturaSeca!!, "Resultado: Cancelada" in s.lecturaSeca!!)
        for (que in listOf("Cobrar", "Lectura seca con chip")) {
            assertTrue(s.avisos.any { "no se acepta «$que»: hay una lectura seca con chip en curso" in it })
        }
        assertTrue(s.avisos.any { "se pidió cancelar la lectura seca con chip" in it })
        assertEquals(0, motor.cuantas("cobrar") + motor.cuantas("cortar"))
        assertTrue(libre())
    }

    /** Con otro dueño no espera: lo dice en el momento. */
    @Test fun `la lectura seca con chip con el lector ocupado lo dice`() {
        conChip()
        val otro = AttemptId.nuevo()
        assertTrue(lector.siguienteFolio(otro))
        assertEquals("Lectura n.º 1\nEl lector está ocupado o colgado", lecturaConChip())
        assertTrue(lector.soltarFolio(otro))
    }

    /**
     * La bandera es el archivo. Cuelga el arranque (la reserva), el kernel (la lectura) y la segunda generación: cada texto dice dónde. Los
     * 300 ms, sólo en la reserva: los otros dos necesitan una reserva sana, y en una máquina lenta ella misma vencería.
     */
    @Test fun `s4 con la bandera vigia-corto el lector del laboratorio usa el tramo de 300 ms`() {
        assertEquals(RelojesDelLector(), relojesDelLaboratorio(carpeta.root))
        carpeta.newFile("vigia-corto")
        val relojes = relojesDelLaboratorio(carpeta.root)
        assertEquals(RelojesDelLector(tramoDelKernelMs = 300, nipMs = 300), relojes)
        val holgados = RelojesDelLector(tramoDelKernelMs = 2_000)
        val nunca = CountDownLatch(1)
        fun cuelga() { nunca.await() }
        try {
            val noRegreso = "una llamada del lector no regresó; cierra y abre la app"
            val casos = listOf<Triple<String, PaxDeMentira.() -> Unit, String>>(
                Triple("reserva", { alIniciar = ::cuelga }, "Colgado al reservar: $noRegreso"),
                Triple("lectura", { lecturaDelChip = { cuelga(); kernel } }, "Resultado: Colgada: $noRegreso"),
            )
            for ((caso, arma, texto) in casos) {
                conChip(if (caso == "reserva") relojes else holgados, arma)
                val salio = lecturaConChip()
                assertTrue("$caso: $salio", texto in salio)
                assertTrue(caso, lector.colgado())
                assertEquals("Lectura n.º 2\nEl lector está ocupado o colgado", lecturaConChip())
            }
            conChip(holgados) { segunda = { cuelga(); null } }
            val salio = espera { leerEnSecoConChip(lector, AttemptId.nuevo(), ModoDeCierre.BANCO_NO_CONTESTO, 0, plazoDeLaEvidenciaMs = 4_000) }
            assertTrue(salio, "Resultado: Leída" in salio && salio.endsWith("Sin evidencia en 4000 ms: se colgó después de leer; $noRegreso"))
        } finally {
            nunca.countDown()
        }
    }

    /** El folio está ENTERO en su archivo cuando el motor lo recibe; el segundo toque, con el cobro en curso, se rechaza. */
    @Test fun `el folio va al historial antes de cobrar y dos toques son un folio`() {
        armado()
        val recibio = CompletableDeferred<AttemptId>()
        val suelta = CompletableDeferred<Unit>()
        val vio = AtomicBoolean(false)
        motor.alCobrar = { s ->
            vio.set(HistorialLocal(File(carpeta.root, "historial")).leer().any { it.folio == s.id && it.importeCentavos == 2_537L })
            recibio.complete(s.id)
            suelta.await()
            emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null))
        }
        lab.orden(Orden.Cobrar(2_537))
        lab.orden(Orden.Cobrar(2_537))
        val folio = espera { recibio.await() }
        suelta.complete(Unit)
        esperar { it.trabajo == null }
        assertTrue(vio.get())
        assertEquals(listOf(folio), historial.leer().map { it.folio })
        assertEquals(1, motor.cuantas("cobrar"))
        assertTrue(lab.situacion.value.avisos.any { "no se acepta «Cobrar»: hay un cobro en curso" in it })
    }

    @Test fun `msi20 el plazo elegido llega a la solicitud`() {
        armado()
        val plazos = Collections.synchronizedList(mutableListOf<Int?>())
        motor.alCobrar = { s -> plazos += s.meses; emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null)) }
        lab.orden(Orden.Cobrar(2_537, 3))
        carrilVacio()
        esperar { it.trabajo == null }
        cobrarYEsperar() // sin plazo
        assertEquals(listOf(3, null), plazos)
    }

    /**
     * Se arma con la identidad aceptada en SIN_IDENTIDAD; guardar otra mientras se arma o ya armado sólo guarda; no se cobra hasta
     * ARMADO, y el rechazo dice por qué. La barrera va al EMPEZAR `recuperar()`: el motor ya existe y sigue ARMANDO (A).
     */
    @Test fun `un solo motor con la identidad del proceso y no se cobra mientras se arma`() {
        val usada = CompletableDeferred<Identidad>()
        val enRecuperar = CompletableDeferred<Unit>()
        val suelta = CompletableDeferred<Unit>()
        fabrica = { usada.complete(it); motor to filas }
        motor.alRecuperar = { enRecuperar.complete(Unit); suelta.await(); emptyList() }
        lab.arrancar()
        esperar { it.motor == EstadoDelMotor.SinIdentidad }
        lab.orden(Orden.Cobrar(2_537)) // todavía sin identidad
        lab.orden(Orden.Guardar("SERIE0099", "4321", ""))
        espera { enRecuperar.await() }
        lab.orden(Orden.Guardar("SERIE0088", "8765", "FISICA02"))
        lab.orden(Orden.Cobrar(2_537))
        carrilVacio()
        assertEquals(EstadoDelMotor.Armando, lab.situacion.value.motor)
        assertTrue(lab.situacion.value.avisos.any { "no se acepta «Cobrar»: falta la identidad" in it })
        assertTrue(lab.situacion.value.avisos.any { "no se acepta «Cobrar»: armando el motor" in it })
        suelta.complete(Unit)
        val s = esperar { it.motor == EstadoDelMotor.Armado && it.avisos.any { a -> "se usará al cerrar y abrir la app" in a } }
        assertEquals(IdentidadTecleada("SERIE0099", "4321", "SERIE0099").identidad(), espera { usada.await() })
        assertEquals(false, s.guardadaEsLaDelMotor)
        lab.orden(Orden.Guardar("SERIE0077", "1111", ""))
        esperar { it.avisos.count { a -> "se usará al cerrar y abrir la app" in a } == 2 }
        assertEquals(IdentidadTecleada("SERIE0077", "1111", "SERIE0077"), ArchivoDeIdentidad(carpeta.root).leer().getOrNull())
        assertEquals(1, fabricas.get())
        assertEquals(1, lab.situacion.value.motoresArmados)
        assertEquals(0, motor.cuantas("cobrar"))
    }

    /** Si fabricar o el `recuperar()` al armar lanzan, FALLO con su clase (nunca ARMADO) y «Cobrar» no se acepta. */
    @Test fun `si fabricar o recuperar al armar lanza queda FALLO y no se cobra`() {
        motor.alRecuperar = { error("la libreta tronó") }
        lab.arrancar()
        esperar { it.motor == EstadoDelMotor.SinIdentidad } // «Guardar» se rechaza mientras se comprueba el archivo
        lab.orden(Orden.Guardar("SERIE0099", "4321", ""))
        val s = esperar { it.motor is EstadoDelMotor.Fallo && it.identidadGuardada }
        assertEquals(EstadoDelMotor.Fallo("IllegalStateException"), s.motor)
        assertEquals("no se armó el motor: IllegalStateException; cierra y abre la app", porQueNoCobra(s))
        lab.orden(Orden.Cobrar(2_537))
        carrilVacio()
        assertEquals(0, motor.cuantas("cobrar"))
        assertNull(lab.situacion.value.trabajo)
        assertTrue(lab.situacion.value.avisos.any { "no se acepta «Cobrar»: no se armó el motor: IllegalStateException; cierra y abre la app" in it })
        fabrica = { error("no abrió") } // otro proceso: la identidad ya está guardada
        val otro = nuevo().also { it.arrancar() }
        assertEquals(EstadoDelMotor.Fallo("IllegalStateException"), esperar(otro) { it.motor is EstadoDelMotor.Fallo }.motor)
    }

    /**
     * En FALLO, «Guardar» sólo guarda: nunca arma otra vez (en la app, un segundo `crearMotorDeCobro` en el mismo proceso truena).
     * Cada escritura termina con un aviso «identidad guardada…»; el segundo dice qué se hizo con el motor.
     */
    @Test fun `guardar con el motor en FALLO solo guarda y no fabrica otro`() {
        fabrica = { error("no abrió") }
        lab.arrancar()
        esperar { it.motor == EstadoDelMotor.SinIdentidad }
        lab.orden(Orden.Guardar("SERIE0099", "4321", ""))
        esperar { it.motor is EstadoDelMotor.Fallo }
        lab.orden(Orden.Guardar("SERIE0088", "8765", ""))
        val s = esperar { it.avisos.count { a -> "identidad guardada" in a } == 2 }
        assertEquals("identidad guardada: se usará al cerrar y abrir la app", s.avisos.last { "identidad guardada" in it }.substringAfter(' '))
        assertEquals(IdentidadTecleada("SERIE0088", "8765", "SERIE0088"), ArchivoDeIdentidad(carpeta.root).leer().getOrNull())
        assertEquals(1, fabricas.get())
        assertEquals(EstadoDelMotor.Fallo("IllegalStateException"), lab.situacion.value.motor)
    }

    /** Con el motor caído el lector se sigue revisando: la lectura seca no depende del motor. */
    @Test fun `la lectura seca se acepta con el motor en FALLO`() {
        fabrica = { error("no abrió") }
        val lecturas = AtomicInteger()
        val suelta = CompletableDeferred<Unit>()
        enSeco = { lecturas.incrementAndGet(); suelta.await(); "Resultado: Leída" }
        lab.arrancar()
        esperar { it.motor == EstadoDelMotor.SinIdentidad }
        lab.orden(Orden.Guardar("SERIE0099", "4321", ""))
        esperar { it.motor is EstadoDelMotor.Fallo }
        lab.orden(Orden.LecturaSeca)
        carrilVacio()
        assertEquals(Trabajo.LecturaSeca, lab.situacion.value.trabajo) // aceptada: la lectura sigue en curso, nunca un rechazo
        suelta.complete(Unit)
        assertEquals("Lectura n.º 1\nResultado: Leída", esperar { it.trabajo == null }.lecturaSeca)
        assertEquals(1, lecturas.get())
    }

    /**
     * Contrato de L-c: se suelta al terminar o si el intento aborta, no mientras el motor lee; el informe y los finales que publica
     * el motor van a su folio («final publicado», B); ocupado, ni folio ni motor.
     */
    @Test fun `el lector se suelta al terminar o si el intento aborta y ocupado no cobra`() {
        armado()
        cobrarYEsperar()
        assertTrue(libre())
        motor.alCobrar = { error("se cayó") }
        assertTrue("el intento tronó: IllegalStateException" in notas(cobrarYEsperar()))
        assertTrue(libre())
        val tarjeta = CountDownLatch(1)
        pax.sondeo = { aguanta(tarjeta); Sondeo.TARJETA }
        motor.alCobrar = leyendo()
        lab.orden(Orden.Cobrar(2_537))
        aguanta(pax.enSondeo)
        assertFalse(libre())
        tarjeta.countDown()
        esperar { it.trabajo == null }
        assertTrue(libre())
        val leido = historial.leer().last().folio // el informe de L-c y un final publicado, en SU folio y aparte del Flow
        espera { lab.folios.first { "lector: LEIDA · código 0 · VISA · entrada SIN_CONTACTO · 9F02 2537 · lector cerrado" in it } }
        espera {
            motor.tardias.subscriptionCount.first { it > 0 }
            motor.tardias.emit(leido to EventoDeCobro.NoSeCobro)
            motor.tardias.emit(AttemptId.nuevo() to EventoDeCobro.NoSeCobro) // regresa cuando el colector terminó con la primera
        }
        assertTrue("final publicado: NoSeCobro" in notas(leido))
        assertEquals(listOf("PideTarjeta", "PorConfirmar \$25.37"), notas(leido).filterNot { it.startsWith("lector:") || it.startsWith("final publicado:") })
        // H7: con el lector tomado por otro folio, el laboratorio ya no lo aparta: el motor espera su reserva y lee al soltarse.
        val otro = AttemptId.nuevo()
        assertTrue(lector.siguienteFolio(otro))
        lab.orden(Orden.Cobrar(2_537))
        espera { while (motor.cuantas("cobrar") < 4) delay(10) }
        Thread.sleep(100)
        assertFalse(lab.situacion.value.trabajo == null) // esperando su reserva
        assertTrue(lector.soltarFolio(otro))
        esperar { it.trabajo == null }
        assertTrue(libre())
    }

    /** «Cancelar» con el motor arrancado: `detener` antes de `cortar`, y el COBRO no termina mientras el corte no regresa (Codex r3 #3). */
    @Test fun `cancelar con el motor arrancado detiene el lector antes de cortar y el cobro espera al corte`() = conHiloLento { l, hilo ->
        pax.sondeo = { aguanta(pax.parado); Sondeo.PARADO }
        motor.alCobrar = leyendo()
        val vioLaParada = AtomicBoolean(false)
        val sueltaCorte = CompletableDeferred<Unit>()
        // La parada va en un ayudante: aquí sólo llega si `detener` ya se llamó, porque el corte no regresa hasta verla.
        motor.alCortar = { vioLaParada.set(pax.parado.await(5, TimeUnit.SECONDS)); sueltaCorte.await() }
        l.orden(Orden.Cobrar(2_537))
        aguanta(pax.enSondeo)
        l.orden(Orden.Cancelar)
        espera { l.folios.first { "NoSalioAlBanco · CANCELADA_EN_LECTOR" in it } } // el Flow ya terminó
        carrilVacio()
        hilo.submit {}.get(10, TimeUnit.SECONDS) // el intento avanzó todo lo que podía
        carrilVacio()
        assertTrue(l.situacion.value.trabajo is Trabajo.Cobro)
        sueltaCorte.complete(Unit)
        esperar(l) { it.trabajo == null }
        val folio = historial.leer().last().folio
        assertTrue(vioLaParada.get())
        assertTrue("corte: CORTADO" in notas(folio))
    }

    /** «Cancelar» antes de que exista el folio: el intento existe desde el toque y lo recuerda; nunca se llama al motor. */
    @Test fun `cancelar antes de que exista el folio no llama al motor`() = conHiloLento { l, hilo ->
        val tapon = CountDownLatch(1)
        hilo.execute { aguanta(tapon) }
        l.orden(Orden.Cobrar(2_537))
        l.orden(Orden.Cancelar)
        carrilVacio()
        assertTrue(historial.leer().isEmpty())
        tapon.countDown()
        esperar(l) { it.trabajo == null }
        assertEquals(0, motor.cuantas("cobrar"))
        assertEquals(0, motor.cuantas("cortar"))
        assertTrue(libre())
        val folio = historial.leer().single().folio
        assertTrue("cancelado antes de arrancar el motor" in notas(folio))
        // F: la fila cambia sin ningún evento. Con el pintor quieto (el carril y el hilo vacíos, tres veces: cada cambio llega al
        // pintor en dos saltos, el colector de su `StateFlow` y el de `combine`), sólo `releer()` la trae.
        carrilVacio()
        repeat(3) { hilo.submit {}.get(10, TimeUnit.SECONDS) }
        filas.filas[folio] = IntentoEntity(folio.valor, Operacion.VENTA, VENUE, 2_537, false, "1", "S1", Ambiente.SANDBOX, "x", Origen.LOCAL_SIN_SOLICITUD, estado = EstadoDelIntento.NO_SALIO)
        l.releer()
        assertTrue(espera { l.folios.first { "— ${folio.valor} \$25.37: fila NO_SALIO" in it } }.isNotEmpty())
    }

    /** Si el folio no se puede guardar, no se llama al motor, el lector queda libre y la pantalla lo dice (Codex r3 #5). */
    @Test fun `si el folio no se puede guardar no se llama al motor`() {
        armado()
        File(carpeta.root, "historial").apply { deleteRecursively(); writeText("no es carpeta") }
        lab.orden(Orden.Cobrar(2_537))
        esperar { it.trabajo == null && it.avisos.any { a -> "no se pudo guardar el folio: " in a } }
        assertEquals(0, motor.cuantas("cobrar"))
        assertTrue(libre())
    }

    /** La lectura seca entra por el carril, con cualquier motor: no con un cobro en curso, ni un cobro con ella en curso (Codex r3 #2). */
    @Test fun `la lectura seca entra por el carril y no convive con un cobro`() {
        lab.orden(Orden.LecturaSeca) // sin motor
        assertEquals("Lectura n.º 1\nseca", esperar { it.trabajo == null && it.lecturaSeca?.endsWith("seca") == true }.lecturaSeca)
        armado()
        val enLectura = CompletableDeferred<Unit>()
        val suelta = CompletableDeferred<Unit>()
        enSeco = { enLectura.complete(Unit); suelta.await(); "Resultado: Leída" }
        lab.orden(Orden.LecturaSeca)
        espera { enLectura.await() }
        lab.orden(Orden.Cobrar(2_537))
        carrilVacio()
        assertEquals(Trabajo.LecturaSeca, lab.situacion.value.trabajo)
        assertEquals(0, motor.cuantas("cobrar"))
        suelta.complete(Unit)
        assertEquals("Lectura n.º 2\nResultado: Leída", esperar { it.trabajo == null }.lecturaSeca)
        val sigue = CompletableDeferred<Unit>()
        motor.alCobrar = { sigue.await(); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null)) }
        lab.orden(Orden.Cobrar(2_537))
        lab.orden(Orden.LecturaSeca)
        carrilVacio()
        assertTrue(lab.situacion.value.trabajo is Trabajo.Cobro)
        assertTrue(lab.situacion.value.avisos.any { "no se acepta «Lectura seca»: hay un cobro en curso" in it })
        sigue.complete(Unit)
        esperar { it.trabajo == null }
    }

    /**
     * Un proceso nuevo con folios de antes: arma solo con la identidad guardada y relee la libreta; sin fila ≠ ilegible ≠ fila. Un
     * «Guardar» mientras se comprueba el archivo (antes de leerlo) se rechaza, y arma la del archivo (1a).
     */
    @Test fun `al abrir arma con la identidad guardada y relee la libreta sin depender de eventos`() {
        val delArchivo = IdentidadTecleada.de("SERIE0099", "4321", "")
        ArchivoDeIdentidad(carpeta.root).guardar(delArchivo)
        val usada = AtomicReference<Identidad?>()
        fabrica = { usada.set(it); motor to filas }
        val (x, y, z) = List(3) { AttemptId.nuevo() }
        HistorialLocal(File(carpeta.root, "historial")).apply { anotarFolio(x, 100); anotarFolio(y, 200); anotarFolio(z, 300) }
        filas.filas[x] = IntentoEntity(x.valor, Operacion.VENTA, VENUE, 100, false, "1", "S1", Ambiente.SANDBOX, "x", Origen.LOCAL_SIN_SOLICITUD, estado = EstadoDelIntento.APROBADO, enviadoEnMs = 5)
        filas.ilegibles += z
        val otro = nuevo(HistorialLocal(File(carpeta.root, "historial")))
        espera { otro.folios.first { "— ${x.valor} \$1.00: la libreta se lee cuando el motor esté armado" in it } }
        otro.orden(Orden.Guardar("SERIE0077", "1111", "")) // sin `arrancar()` todavía: COMPROBANDO
        carrilVacio()
        assertTrue(otro.situacion.value.avisos.any { "no se acepta «Guardar»: comprobando la identidad guardada" in it })
        otro.arrancar()
        val s = esperar(otro) { it.motor == EstadoDelMotor.Armado }
        assertEquals(delArchivo.identidad(), usada.get()) // armó la del archivo
        assertEquals(delArchivo, ArchivoDeIdentidad(carpeta.root).leer().getOrNull()) // y el archivo no cambió
        val texto = espera { otro.folios.first { "fila APROBADO" in it } }
        assertTrue(texto, "— ${y.valor} \$2.00: sin fila guardada por el motor" in texto)
        assertTrue(texto, "— ${z.valor} \$3.00: fila ILEGIBLE (IllegalStateException): por confirmar" in texto)
        assertTrue(texto, "Libreta: reportes pendientes 0 · filas ilegibles 1" in texto)
        assertEquals(true, s.guardadaEsLaDelMotor)
        assertEquals(1, fabricas.get())
    }

    /**
     * Al abrir, hasta leer el archivo de la identidad: COMPROBANDO, no «falta», y «Cobrar» se rechaza con ese aviso. Al leerlo,
     * sin identidad, la cabeza dice lo que busca la revisión en el aparato (C).
     */
    @Test fun `al abrir dice comprobando hasta leer el archivo de la identidad`() = conHiloLento(armar = false) { l, hilo ->
        val tapon = CountDownLatch(1)
        hilo.execute { aguanta(tapon) } // `archivo.leer()` de `arrancar()` no corre hasta soltarlo
        l.arrancar()
        l.orden(Orden.Cobrar(2_537))
        carrilVacio()
        val antes = l.situacion.value
        assertEquals(EstadoDelMotor.Comprobando, antes.motor)
        assertTrue(antes.avisos.any { "no se acepta «Cobrar»: comprobando la identidad guardada" in it })
        assertEquals(
            listOf("Motor: COMPROBANDO · motores armados: 0", "Identidad guardada: comprobando", "Cobrar: apagado: comprobando la identidad guardada"),
            textoDeLaSituacion(antes).lines().take(3),
        )
        tapon.countDown()
        val leida = esperar(l) { it.motor == EstadoDelMotor.SinIdentidad }
        assertEquals(
            listOf("Motor: SIN_IDENTIDAD · motores armados: 0", "Identidad guardada: no", "Cobrar: apagado: falta la identidad"),
            textoDeLaSituacion(leida).lines().take(3),
        )
    }

    /**
     * Una ruta de identidad que está pero no se lee como una no es «no»: SIN_IDENTIDAD con «ilegible». Ni siquiera como archivo (una
     * carpeta en su lugar), ni sin forma; un «Guardar» reemplaza el que no tiene forma y arma (2).
     */
    @Test fun `un archivo de identidad ilegible no se confunde con ninguno`() {
        val conCarpeta = carpeta.newFolder("con-carpeta")
        assertTrue(File(conCarpeta, "identidad-del-laboratorio.txt").mkdir()) // la ruta está, pero no se puede leer
        val enCarpeta = nuevo(ar = ArchivoDeIdentidad(conCarpeta)).also { it.arrancar() }
        assertEquals(
            listOf("Motor: SIN_IDENTIDAD · motores armados: 0", "Identidad guardada: ilegible", "Cobrar: apagado: falta la identidad"),
            textoDeLaSituacion(esperar(enCarpeta) { it.motor == EstadoDelMotor.SinIdentidad }).lines().take(3),
        )
        File(carpeta.root, "identidad-del-laboratorio.txt").writeText("SERIE 0099\n4321\nSERIE0099\n") // sin forma
        lab.arrancar()
        val s = esperar { it.motor == EstadoDelMotor.SinIdentidad }
        assertEquals(
            listOf("Motor: SIN_IDENTIDAD · motores armados: 0", "Identidad guardada: ilegible", "Cobrar: apagado: falta la identidad"),
            textoDeLaSituacion(s).lines().take(3),
        )
        lab.orden(Orden.Guardar("SERIE0099", "4321", ""))
        val armadoYa = esperar { it.motor == EstadoDelMotor.Armado }
        assertEquals("Identidad guardada: sí (la del motor)", textoDeLaSituacion(armadoYa).lines()[1])
        assertEquals(IdentidadTecleada("SERIE0099", "4321", "SERIE0099"), ArchivoDeIdentidad(carpeta.root).leer().getOrNull())
    }

    /**
     * La primera identidad arma SÓLO cuando ya está escrita (D), de una en una (1). Si el escritor truena: el aviso, el motor sigue
     * sin identidad y sin fábrica, y un «Guardar» después que sí se escribe arma (1c). Mientras el escritor no termina: otro
     * «Guardar» se rechaza (1b), «Cobrar» también y la fábrica no se llama; al terminar arma UNA vez con la PRIMERA, la del disco.
     */
    @Test fun `la primera identidad arma solo cuando ya esta escrita`() {
        val dir = File(carpeta.root, "no-existe")
        val sinCarpeta = nuevo(ar = ArchivoDeIdentidad(dir)).also { it.arrancar() }
        esperar(sinCarpeta) { it.motor == EstadoDelMotor.SinIdentidad }
        sinCarpeta.orden(Orden.Guardar("SERIE0099", "4321", ""))
        val fallida = esperar(sinCarpeta) { it.avisos.any { a -> "la identidad no se pudo guardar: " in a } }
        assertEquals(EstadoDelMotor.SinIdentidad, fallida.motor)
        assertFalse(fallida.identidadGuardada)
        carrilVacio()
        assertEquals(0, fabricas.get())
        assertTrue(dir.mkdir()) // ahora sí se puede escribir
        sinCarpeta.orden(Orden.Guardar("SERIE0099", "4321", ""))
        esperar(sinCarpeta) { it.motor == EstadoDelMotor.Armado }
        assertEquals(1, fabricas.get())
        fabricas.set(0)
        conHiloLento(armar = false) { l, hilo ->
            val enDisco = AtomicReference<IdentidadTecleada?>()
            fabrica = { enDisco.set(ArchivoDeIdentidad(carpeta.root).leer().getOrNull()); motor to filas }
            l.arrancar()
            esperar(l) { it.motor == EstadoDelMotor.SinIdentidad }
            val tapon = CountDownLatch(1)
            hilo.execute { aguanta(tapon) } // el escritor no corre hasta soltarlo
            l.orden(Orden.Guardar("SERIE0099", "4321", ""))
            l.orden(Orden.Guardar("SERIE0088", "8765", "")) // con la primera escribiéndose
            l.orden(Orden.Cobrar(2_537))
            carrilVacio()
            assertEquals(EstadoDelMotor.SinIdentidad, l.situacion.value.motor)
            assertTrue(l.situacion.value.avisos.any { "no se acepta «Guardar»: se está guardando otra identidad" in it })
            assertTrue(l.situacion.value.avisos.any { "no se acepta «Cobrar»: falta la identidad" in it })
            assertEquals(0, fabricas.get())
            tapon.countDown()
            esperar(l) { it.motor == EstadoDelMotor.Armado }
            val primera = IdentidadTecleada("SERIE0099", "4321", "SERIE0099")
            assertEquals(primera, enDisco.get()) // la fábrica ya la vio escrita: la primera
            assertEquals(primera, ArchivoDeIdentidad(carpeta.root).leer().getOrNull())
            assertEquals(1, fabricas.get())
            assertEquals(0, motor.cuantas("cobrar"))
        }
    }

    /**
     * La frontera de «Cancelar» es UNA decisión del carril (E). Un «Cancelar» que el carril acepta justo después de esa decisión, y
     * antes de que el intento junte el `Flow`, ya encuentra `cobrar` llamado: va con `detener` + `cortar`, y el COBRO termina.
     */
    @Test fun `cancelar justo despues de la decision de arrancar encuentra cobrar ya llamado`() {
        val dePrueba = Thread.currentThread()
        val inyeccion = AtomicReference<((Runnable) -> Unit)?>(null)
        val inyectado = CountDownLatch(1)
        // El carril de esta prueba: el primer encargo que le llega del intento es su decisión de arrancar, y la prueba decide cómo
        // se encola.
        val conInyeccion = Executor { r ->
            val i = if (Thread.currentThread() !== dePrueba) inyeccion.getAndSet(null) else null
            if (i != null) i(r) else carril.execute(r)
        }
        conHiloLento(c = conInyeccion) { l, hilo ->
            val tapa = CountDownLatch(1)
            inyeccion.set { decision ->
                // El tapón sólo entra al hilo cuando la corrutina del intento ya se suspendió en la decisión; la decisión espera a
                // que entre. Así su `resumeWith` siempre despacha la corrutina, que queda detrás del tapón, y no puede seguir en la
                // misma ejecución y adelantarse a la marca.
                val dentro = CountDownLatch(1)
                hilo.execute { dentro.countDown(); aguanta(tapa) }
                carril.execute { aguanta(dentro); decision.run() }
                carril.execute { motor.llamadas += "cancelar" } // la marca: el carril acepta «Cancelar» justo después
                l.orden(Orden.Cancelar)
                inyectado.countDown()
            }
            l.orden(Orden.Cobrar(2_537))
            aguanta(inyectado)
            carrilVacio() // la decisión, la marca y «Cancelar» ya corrieron
            tapa.countDown()
            esperar(l) { it.trabajo == null }
            assertEquals(listOf("cobrar", "cancelar", "cortar"), synchronized(motor.llamadas) { motor.llamadas.filter { it != "recuperar" } })
            assertEquals(1, motor.cuantas("cobrar"))
            assertTrue("corte: CORTADO" in notas(historial.leer().single().folio))
        }
    }

    private companion object {
        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

        /** Sintética: el PAN de prueba público de Visa y $25.37. */
        val TARJETA = mapOf(0x57 to hex("4111111111111111D291210100000000000F"), 0x9F02 to hex("000000002537"))
    }
}
