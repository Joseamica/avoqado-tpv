package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.VENTA
import com.jaac.avoqado_tpv.features.cobropropio.RegistradorDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.assumeElMotorSeOfrece
import com.jaac.avoqado_tpv.features.cobropropio.tarjetaDelAprobado
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import timber.log.Timber
import java.io.File

/**
 * Task 19 (corrección #22): privacidad por CONTENIDO. Un árbol de Timber guarda TODO lo que se imprime mientras el VM cobra por el
 * banco (el motor real, la base real, Blumon y el SERVIDOR simulados): un aprobado con su `/fast` real, un rechazo y un reverso,
 * con la lectura sintética de [LecturasDePrueba]. Lo impreso no trae el PAN, el BIN, los últimos 4, la tarjeta enmascarada que arma
 * [tarjetaDelAprobado] ni un tag EMV de la lectura. Cubre también los `Timber.d` del registro del aprobado en los dos PVM.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LogSinTarjetaTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun escena(prueba: Escena.() -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use { b ->
        val e = Escena(b, legacyShiftBoundaryFixture(), RegistradorDelMotor.TOPE_MS)
        try {
            e.prueba()
        } finally {
            e.cerrar()
        }
    }

    @Test(timeout = 300_000L) fun `ningun log del cobro lleva datos de tarjeta`() {
        assumeElMotorSeOfrece()
        val impreso = StringBuffer()
        // Arreglo r6 (R6.9): cada EVENTO de Timber entero (todas sus líneas y su excepción), para juzgar los del motor completos.
        val eventos = java.util.Collections.synchronizedList(mutableListOf<String>())
        val arbol = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                val evento = if (t != null) message + "\n" + t.stackTraceToString() else message
                eventos += evento
                impreso.append(message).append('\n')
                if (t != null) impreso.append(t.toString()).append('\n')
            }
        }
        Timber.plant(arbol)
        try {
            escena {
                val folio = cobrar("100.00") // centavos 00: Blumon aprueba
                hasta("aprobado y registrado") { exito()?.receipt != null }
                // Arreglo r5 (R5.1): como la del SERVIDOR, la URL del recibo simulado lleva su llave de acceso.
                val recibo = exito()!!.receipt!!
                assertTrue("la URL lleva la llave", recibo.receiptUrl.contains(recibo.accessKey))
                assertEquals("su /fast real", 1, b.servidor.postsFast.count { it.llave == folio })
            }
            escena {
                cobrar("100.05") // 05: rechazo
                hasta("rechazado") { error() != null }
            }
            escena {
                val folio = cobrar("100.20") // 20: silencio y el reverso REVERSADA
                hasta("la venta llegó a Blumon") { b.blumon.simulador.pedidas(VENTA).isNotEmpty() }
                avanzarHasta("reverso confirmado en pantalla") { error() != null }
                assertTrue(b.fila(AttemptId(folio))!!.reversoSalio)
            }
        } finally {
            Timber.uproot(arbol)
        }

        val texto = impreso.toString()
        assertTrue("el árbol vio el registro del aprobado", texto.contains("[Backend Recording]"))

        // Las lecturas que leyó el banco: un criptograma por toque (cada escena empieza en el toque 1).
        val lecturas = listOf(10_000L, 10_005L, 10_020L).flatMap { c -> (1..4).map { LecturasDePrueba.visaPlasticoVenta(c).toque(it) } }
        val lectura = lecturas.first()
        val bin = requireNotNull(lectura.bin())
        val ultimos4 = requireNotNull(lectura.ultimos4())
        assertFalse("el log no trae el PAN", texto.contains(LecturasDePrueba.PAN_VISA))
        assertFalse("el log no trae el BIN", texto.contains(bin))
        assertFalse("el log no trae los últimos 4", texto.contains(ultimos4))
        assertFalse("el log no trae la tarjeta enmascarada", texto.contains(tarjetaDelAprobado(lectura.kernel, bin, ultimos4).maskedPan))
        // Los tags con valor propio (los de 8 o más caracteres que no son sólo ceros: banda, criptograma, importe, 9F10…). El mapa
        // es `internal` del módulo del motor: se lee su campo.
        val campoDeTags = Lectura::class.java.getDeclaredField("tags").apply { isAccessible = true }
        val tags = lecturas.flatMap { (campoDeTags.get(it) as Map<*, *>).values.map { v -> v as String } }.filter { v -> v.length >= 8 && v.any { it != '0' } }.toSet()
        assertTrue(tags.isNotEmpty())
        assertEquals("tags EMV de la lectura en el log", 0, tags.count { texto.contains(it) })
        // Arreglo r4: el recibo que la fila guarda (`registroRecibo`) lleva su llave de acceso; ningún log del motor la trae. Arreglo
        // r5 (R5.1): la URL simulada ya la lleva (como la del SERVIDOR), y los `Timber` de depuración de antes del motor imprimen esa
        // URL (`FastPaymentRecorder` «Fast payment recorded», el PVM «[Receipt]»): quedan fuera de este arreglo, así que se miran las
        // eventos del motor (sus marcas), cada uno entero (arreglo r6, R6.9).
        assertTrue("el árbol vio eventos del motor", synchronized(eventos) { eventos.any { e -> MARCAS_DEL_MOTOR.any { it in e } } })
        assertEquals("eventos del motor con la llave de acceso del recibo", 0, synchronized(eventos) { delMotorConLlave(eventos.toList()) })
    }

    /** Arreglo r6 (R6.9): un evento con la marca en su primera línea y la llave en la segunda (o en su excepción) cuenta. */
    @Test fun `el juez de los eventos del motor mira el evento entero`() {
        assertEquals(1, delMotorConLlave(listOf("📒 [RegistroDelMotor] folio=…0001 registrado\nrecibo=https://x/sim/p?k=llave-pago-sim-1")))
        assertEquals(1, delMotorConLlave(listOf("🚨 [Motor] falló\n" + IllegalStateException("k=llave-pago-sim-2").stackTraceToString())))
        assertEquals("sin marca del motor no se juzga aquí", 0, delMotorConLlave(listOf("[Receipt] URL=https://x/sim/p?k=llave-pago-sim-3")))
    }

    private companion object {
        /** Las marcas de los logs del motor en la app (`[Motor]`, `[Lector]`, el registro del aprobado y su recuperación). */
        val MARCAS_DEL_MOTOR = listOf("[Motor]", "[Lector]", "[RegistroDelMotor]", "[LedgerApproval]")

        /** Cuántos eventos del motor (alguna marca en cualquiera de sus líneas) traen la llave de acceso del recibo simulado. */
        fun delMotorConLlave(eventos: List<String>) = eventos.count { e -> MARCAS_DEL_MOTOR.any { it in e } && "llave-pago-sim" in e }
    }

    /**
     * Revisión de la Task 19 (guarda del código): en los dos PVM ninguna línea con `Timber.` interpola la tarjeta enmascarada, el BIN
     * ni los últimos 4. Cubre los logs a los que el arnés no llega (el recibo, la devolución y el camino viejo del SDK).
     */
    @Test fun `ningun Timber de los dos PVM interpola datos de tarjeta`() {
        val modulo = listOf(File("."), File("app")).first { File(it, "src/sandbox").exists() }
        val dato = Regex("""\$\{?[\w.]*\b(maskedPan|bin|last4|lastFour|ultimos4)\b""")
        val hallazgos = listOf("sandbox", "production").flatMap { sabor ->
            val pvm = File(modulo, "src/$sabor/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt")
            assertTrue("existe ${pvm.path}", pvm.isFile)
            pvm.readLines().withIndex().filter { (_, l) -> "Timber." in l && dato.containsMatchIn(l) }.map { "$sabor:${it.index + 1}" }
        }
        assertEquals("líneas de Timber con datos de tarjeta", emptyList<String>(), hallazgos)
        // Revisión final E2: el error de detectar la marca desde el PAN no se registra con su mensaje (podría traer el número).
        val conMensaje = listOf("sandbox", "production").flatMap { sabor ->
            File(modulo, "src/$sabor/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt").readLines()
                .withIndex().filter { (_, l) -> "Timber." in l && "PAN" in l && "e.message" in l }.map { "$sabor:${it.index + 1}" }
        }
        assertEquals("Timber del PAN con el mensaje del error", emptyList<String>(), conMensaje)
    }

    /** Revisión final E1: el aprobado del motor y el de la pantalla se imprimen sin BIN, últimos 4 ni tarjeta enmascarada. */
    @Test fun `el aprobado se imprime sin datos de tarjeta`() {
        val lectura = LecturasDePrueba.visaPlasticoVenta(10_000L).toque(1)
        val bin = requireNotNull(lectura.bin())
        val ultimos4 = requireNotNull(lectura.ultimos4())
        val tarjeta = tarjetaDelAprobado(lectura.kernel, bin, ultimos4)
        val textos = listOf(
            com.avoqado.cobropropio.dominio.EventoDeCobro.Aprobado(12345L, "ABC123", null, lectura.kernel, null, bin, ultimos4, "0484").toString(),
            com.jaac.avoqado_tpv.features.cobropropio.AprobadoDelMotor(tarjeta, "ABC123", "folio", 12345).toString(),
        )
        for (t in textos) {
            assertFalse("sin BIN", t.contains(bin))
            assertFalse("sin últimos 4", t.contains(ultimos4))
            assertFalse("sin tarjeta enmascarada", t.contains(tarjeta.maskedPan))
        }
    }
}
