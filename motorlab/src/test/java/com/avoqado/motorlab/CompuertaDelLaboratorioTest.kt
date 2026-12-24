package com.avoqado.motorlab

import android.app.Application
import android.os.SystemClock
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.Libreta
import com.pax.jemv.clcommon.KernType
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Task 10 (§8.4, corrección #21): la compuerta del laboratorio (la línea en logcat y la parada de 10 s para el `am force-stop` de
 * la PAX) y la libreta ÚNICA del proceso: el motor escribe y la pantalla lee en la MISMA, abierta una vez con la compuerta.
 * Robolectric sólo para Room; el motor es el de verdad, sin red (la venta se anota y no sale: nada va a Blumon).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF) // OkHttp se queda con el TLS de la primera prueba del proceso (MotorConLectorPaxTest)
class CompuertaDelLaboratorioTest {
    @get:Rule val carpeta = TemporaryFolder()

    @Test fun `con la bandera escribe la linea y espera 10 s`() {
        val pasos = mutableListOf<String>()
        val compuerta = compuertaDelLaboratorio(bandera = { true }, escribir = { pasos += it }, dormir = { pasos += "duerme $it" })

        compuerta(Compuerta.ANTES_DE_ABRIR, "anotar")
        compuerta(Compuerta.DESPUES_DEL_COMMIT, "marcarEnviado")

        // La línea ANTES de la espera: el script la ve y mata la app mientras duerme.
        assertEquals(
            listOf("COMPUERTA anotar-ANTES_DE_ABRIR", "duerme 10000", "COMPUERTA marcarEnviado-DESPUES_DEL_COMMIT", "duerme 10000"),
            pasos,
        )
    }

    @Test fun `sin la bandera no hace nada`() {
        val pasos = mutableListOf<String>()
        var prendida = false
        val compuerta = compuertaDelLaboratorio(bandera = { prendida }, escribir = { pasos += it }, dormir = { pasos += "duerme $it" })

        compuerta(Compuerta.ANTES_DE_ABRIR, "anotar")
        assertEquals(emptyList<String>(), pasos)
        // La bandera se lee en cada escritura: prenderla a media corrida (el archivo de la PAX) basta.
        prendida = true
        compuerta(Compuerta.DESPUES_DEL_COMMIT, "anotar")
        assertEquals(listOf("COMPUERTA anotar-DESPUES_DEL_COMMIT", "duerme 10000"), pasos)
    }

    @Test fun `con el nombre de una compuerta en el archivo solo se detiene en esa`() {
        val archivo = File(carpeta.root, "compuertas")
        val pasos = mutableListOf<String>()
        val compuerta = compuertaDelLaboratorio(bandera = { detieneEn(archivo, it) {} }, escribir = { pasos += it }, dormir = {})
        fun escrituras() {
            pasos.clear()
            for (op in listOf("reservarContador", "marcarEnviado")) for (cuando in Compuerta.entries) compuerta(cuando, op)
        }

        escrituras()
        assertEquals("sin el archivo", emptyList<String>(), pasos)
        archivo.writeText("marcarEnviado-ANTES_DE_ABRIR\n") // como lo deja `echo`
        escrituras()
        assertEquals(listOf("COMPUERTA marcarEnviado-ANTES_DE_ABRIR"), pasos)
        archivo.writeText("")
        escrituras()
        assertEquals("vacío: en todas", 4, pasos.size)
    }

    @Test fun `con un nombre mal escrito dice por cuales pasa sin detener ni repetir el archivo`() {
        val archivo = File(carpeta.root, "compuertas")
        archivo.writeText("marcarEnvaido-ANTES_DE_ABRIR")
        val lineas = mutableListOf<String>()
        val compuerta = compuertaDelLaboratorio(
            bandera = { detieneEn(archivo, it) { linea -> lineas += linea } }, escribir = { lineas += it }, dormir = { lineas += "duerme" },
        )

        compuerta(Compuerta.ANTES_DE_ABRIR, "marcarEnviado")
        compuerta(Compuerta.DESPUES_DEL_COMMIT, "marcarEnviado")

        assertEquals(
            listOf(
                "PASA marcarEnviado-ANTES_DE_ABRIR: el archivo pide otra",
                "PASA marcarEnviado-DESPUES_DEL_COMMIT: el archivo pide otra",
            ),
            lineas,
        )
    }

    /** Como texto: la fábrica habla con el sandbox de Blumon y no se puede armar una venta aquí. Lo que hace cada pieza lo prueba `:cobropropio`. */
    @Test fun `s5 la fabrica del laboratorio abre el chip y pasa la forma y la respuesta perdida`() {
        val fuente = File("src/main/java/com/avoqado/motorlab/AppDelLaboratorio.kt").readText()
        val llamada = fuente.substringAfter("val motor = crearMotorDeCobro(").substringBefore("\n    )")
        for (parte in listOf("abrirChip = true,", "formaDelSobre = formaDelSobre,", "perderLaRespuesta = perderLaRespuesta,"))
            assertTrue("$parte en $llamada", parte in llamada)
        val deLaApp = fuente.substringAfter("fabrica = fabricaDelLaboratorio(").substringBefore("lecturaSeca =")
        for (parte in listOf("laboratorio.nota(folio, \"Sobre: \$forma\")", "perderLaRespuesta = respuestaPerdida::consumir,"))
            assertTrue("$parte en $deLaApp", parte in deLaApp)
        assertTrue("el archivo", "File(noBackupFilesDir, \"respuesta-perdida\")" in fuente)
    }

    /** Sin esto, la primera venta después de abrir la app daría por olvidada a la tarjeta que entra mientras se conecta. */
    @Test(timeout = 60_000) fun `al armar el motor el lector queda alistado`() {
        val pax = PaxDeMentira()
        val lector = LectorPax(pax, SIN_RED)
        val fabrica = fabricaDelLaboratorio(RuntimeEnvironment.getApplication(), lector, SIN_RED, "http://127.0.0.1:1/", { _, _ -> })
        fueraDelPrincipal { fabrica(IdentidadTecleada.de("SERIE0099", "4321", "").identidad()) }
        assertTrue(lector.sinVueltasPendientes())
        assertEquals(listOf("chip:iniciar", "chip:cerrarIcc", "chip:ranura"), pax.pasosConChip())
    }

    @Test fun `s6 la respuesta perdida se consume una vez y escribe su linea`() {
        val archivo = File(carpeta.root, "respuesta-perdida")
        val lineas = mutableListOf<String>()
        val perdida = RespuestaPerdida(archivo) { lineas += it }
        assertFalse("sin el archivo", perdida.consumir())

        archivo.createNewFile()
        assertTrue(perdida.consumir())
        assertFalse("el archivo se borró", archivo.exists())
        assertFalse("vale para un solo cobro", perdida.consumir())
        assertEquals(listOf("COMPUERTA respuesta-perdida-ARMADA"), lineas)
    }

    @Test(timeout = 60_000) fun `el motor y el visor usan la misma libreta`() {
        val lineas = CopyOnWriteArrayList<String>()
        val aperturas = AtomicInteger()
        val filas = AtomicReference<Filas>()
        val dir = carpeta.newFolder()
        val lector = LectorPax(PaxQueNoLee(), SIN_RED)
        val fabrica = fabricaDelLaboratorio(
            RuntimeEnvironment.getApplication(), lector, SIN_RED, "http://127.0.0.1:1/",
            compuertaDelLaboratorio(bandera = { true }, escribir = { lineas += it }, dormir = {}),
        ) { c, nombre, k -> aperturas.incrementAndGet(); Libreta.abrir(c, nombre, k) }
        ArchivoDeIdentidad(dir).guardar(IdentidadTecleada.de("SERIE0099", "4321", ""))
        val historial = HistorialLocal(File(dir, "historial"))
        val carril = Executors.newSingleThreadExecutor()
        val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val lab = Laboratorio(
            historial, lector, ArchivoDeIdentidad(dir), { fabrica(it).also { p -> filas.set(p.second) } }, { "seca" }, alcance,
            carril, SystemClock::elapsedRealtime,
        )
        try {
            lab.arrancar()
            hasta("el motor se armó") { lab.situacion.value.motor == EstadoDelMotor.Armado }
            val antesDeCobrar = lineas.size // las de `recuperar()` al armar

            lab.orden(Orden.Cobrar(2_550))
            hasta("el cobro terminó") {
                val folio = historial.leer().singleOrNull()?.folio
                folio != null && lab.situacion.value.trabajo == null && fueraDelPrincipal { filas.get().buscar(folio) } != null
            }

            assertEquals("una sola apertura de la libreta en el proceso", 1, aperturas.get())
            val delCobro = lineas.drop(antesDeCobrar)
            assertEquals("la primera escritura del cobro es el anotar del MOTOR: $delCobro", "COMPUERTA anotar-ANTES_DE_ABRIR", delCobro.firstOrNull())
            assertEquals("un solo anotar: el visor sólo lee", 1, delCobro.count { it == "COMPUERTA anotar-ANTES_DE_ABRIR" })
            // El visor lee lo que escribió el motor: la misma libreta.
            val f = fueraDelPrincipal { filas.get().buscar(historial.leer().single().folio) }
            assertNotNull(f)
            assertEquals(EstadoDelIntento.NO_SALIO, f!!.estado)
            assertEquals(MotivoNoSalio.SIN_RED, f.motivoNoSalio)
            assertTrue("la escritura del motor terminó su commit: $delCobro", "COMPUERTA anotar-DESPUES_DEL_COMMIT" in delCobro)
        } finally {
            alcance.cancel()
            carril.shutdownNow()
        }
    }

    /** Room no deja leer en el hilo principal (el de la prueba en Robolectric); el laboratorio siempre lee fuera de él. */
    private fun <T> fueraDelPrincipal(b: () -> T): T = CompletableFuture.supplyAsync(b).get(20, TimeUnit.SECONDS)

    private fun hasta(nombre: String, cond: () -> Boolean) {
        val fin = System.nanoTime() + 20_000_000_000L
        while (!cond()) {
            check(System.nanoTime() < fin) { "«$nombre» no pasó en 20 s" }
            Thread.sleep(20)
        }
    }

    /** Sin red: la venta se anota y no sale (`SIN_RED`); el motor nunca le pide la tarjeta a la PAX. */
    private object SIN_RED : Red {
        override fun hayRed() = false
    }

    /** Una PAX que nunca da tarjeta: si el motor llegara a leer, vencería. */
    private class PaxQueNoLee : Pax {
        override fun preparar(importeCentavos: Long, operacion: Operacion): Int = 0
        override fun sondear(esperaMs: Long): Sondeo = Sondeo.VENCIO
        override fun pararSondeo() = Unit
        override fun leerConElKernel() = Kernel(KernType.KERNTYPE_VIS, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_NO_CVM)
        override fun tag(tag: Int): ByteArray? = null
        override fun cerrarPicc() = Unit
    }
}
