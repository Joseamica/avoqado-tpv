package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.OnlineResult
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * La medición de chip (rumbo A del 26-nov) con un chip de mentira: lo nativo se mide en la PAX. Aquí sólo la lógica: la decisión
 * «siguió ocupada», el texto, la respuesta inventada, el oyente del NIP y el orden de los pasos. Ningún dato de una tarjeta: los
 * tags son inventados.
 */
class MedicionDeChipTest {

    private fun reloj() = System.nanoTime() / 1_000_000

    private class ChipDeMentira : ChipDePrueba {
        val llamadas: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val detects = AtomicInteger()
        private val sondeos = AtomicInteger()
        @Volatile var puesta: (Int) -> Boolean = { n -> n in 2..3 } // al empezar no; luego dos veces puesta y se retira
        @Volatile var gano: (Int) -> Gano = { n -> if (n == 1) Gano.CHIP else Gano.VENCIO }
        @Volatile var antena = 0
        @Volatile var fallaAlCerrarIcc = false
        @Volatile var alCancelarNip: () -> Unit = {}
        @Volatile var alLeer: (IEmvTransProcessListener) -> Kernel = { o ->
            o.showConfirmCard()
            o.onCardHolderPwd(false, 3, byteArrayOf(0)) // fuera de línea, como lo llama el kernel
            Kernel(null, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_SIG)
        }
        @Volatile var alCompletar: () -> Completado = { completadoDe(0, ACType.AC_AAC, null) }
        @Volatile var tags: Map<Int, ByteArray> = mapOf(
            0x9F34 to byteArrayOf(0x41, 0x03, 0x02), // NIP fuera de línea cifrado, verificado
            0x95 to byteArrayOf(0, 0, 0, (0x80).toByte(), 0),
            0x9F27 to byteArrayOf((0x80).toByte()),
        )
        @Volatile var respuesta: IssuerRspData? = null
        val parado = CountDownLatch(1)

        override fun tarjetaPuesta(): Boolean = puesta(detects.incrementAndGet()).also { llamadas += "detect" }
        override fun prepararContacto(importeCentavos: Long): Int = 0.also { llamadas += "prepararContacto" }
        override fun prepararAntena(importeCentavos: Long): Int = antena.also { llamadas += "prepararAntena" }
        override fun sondearChip(conAntena: Boolean, esperaMs: Long): Gano {
            llamadas += "sondear ${if (conAntena) "ICC_PICC" else "ICC"} $esperaMs"
            return gano(sondeos.incrementAndGet())
        }
        override fun leerChip(oyente: IEmvTransProcessListener): Kernel = alLeer(oyente).also { llamadas += "leerChip" }
        override fun tagDelChip(tag: Int): ByteArray? {
            llamadas += "tag %X".format(tag)
            return tags[tag]
        }
        override fun completar(respuesta: IssuerRspData, alEntrar: () -> Unit, alSalir: () -> Unit): Completado {
            llamadas += "completar"
            this.respuesta = respuesta
            alEntrar()
            try {
                return alCompletar()
            } finally {
                alSalir()
            }
        }
        override fun pararSondeo() {
            llamadas += "pararSondeo"
            parado.countDown()
        }
        override fun cerrarIcc() {
            llamadas += "cerrarIcc"
            check(!fallaAlCerrarIcc)
        }
        override fun cerrarPicc() { llamadas += "cerrarPicc" }
        override fun cancelarNip() {
            llamadas += "cancelarNip"
            alCancelarNip()
        }
        fun cuantas(que: String) = synchronized(llamadas) { llamadas.count { it == que } }
    }

    private val lector = LectorPax(
        object : Pax {
            override fun preparar(importeCentavos: Long, operacion: Operacion) = 0
            override fun sondear(esperaMs: Long) = Sondeo.VENCIO
            override fun pararSondeo() = Unit
            override fun leerConElKernel() = Kernel(null, 0, null, null)
            override fun tag(tag: Int): ByteArray? = null
            override fun cerrarPicc() = Unit
        },
        object : Red { override fun hayRed() = true },
    )

    private fun MedidorDeChip.espera(vararg que: String): String =
        runBlocking { withTimeout(10_000) { texto.first { t -> que.all { it in t } } } }

    @Test fun `la decision siguio ocupada`() {
        assertEquals(Ocupacion.A_TIEMPO, ocupacion(dura = 9_999, regreso = true, abandonada = false, aviso = 10_000))
        assertEquals(Ocupacion.TARDE, ocupacion(dura = 10_000, regreso = true, abandonada = false, aviso = 10_000))
        assertEquals(Ocupacion.TARDE, ocupacion(dura = 130_000, regreso = true, abandonada = true, aviso = 10_000))
        assertEquals(Ocupacion.EN_CURSO, ocupacion(dura = 9_999, regreso = false, abandonada = false, aviso = 10_000))
        assertEquals(Ocupacion.SIGUE_OCUPADA, ocupacion(dura = 10_000, regreso = false, abandonada = false, aviso = 10_000))
        assertEquals(Ocupacion.NO_REGRESO, ocupacion(dura = 120_000, regreso = false, abandonada = true, aviso = 10_000))
    }

    @Test fun `la respuesta del banco es inventada y sin red`() {
        val mudo = respuestaDeMentira(ModoDeCierre.BANCO_NO_CONTESTO)
        assertEquals(OnlineResult.ONLINE_FAILED.toByte(), mudo.onlineResult)
        assertEquals(0, mudo.authData.size + mudo.respCode.size + mudo.authCode.size + mudo.script.size)
        val aprobado = respuestaDeMentira(ModoDeCierre.APROBADO_DE_MENTIRA)
        assertEquals(OnlineResult.ONLINE_APPROVE.toByte(), aprobado.onlineResult)
        assertEquals("0A1B2C3D4E5F6A7B3030", hex(aprobado.authData)) // 91 = ARPC inventado + 8A, como el SDK
        assertEquals("3030", hex(aprobado.respCode))
        assertEquals("LAB001", String(aprobado.authCode, Charsets.US_ASCII))
        assertEquals(0, aprobado.script.size)
    }

    @Test fun `la segunda generacion se arma como el SDK y la regla del 91 sigue donde se busca`() {
        fun de(k: Kernel) = k.codigo to k.resultado
        assertEquals(0 to TransResultEnum.RESULT_ONLINE_APPROVED, de(resultadoDeLaSegunda(0, ACType.AC_TC)))
        assertEquals(1 to TransResultEnum.RESULT_ONLINE_CARD_DENIED, de(resultadoDeLaSegunda(0, ACType.AC_AAC)))
        assertEquals(-11 to TransResultEnum.RESULT_ONLINE_CARD_DENIED, de(resultadoDeLaSegunda(-11, ACType.AC_TC)))
        assertEquals(0 to TransResultEnum.RESULT_ONLINE_CARD_DENIED, de(resultadoDeLaSegunda(0, ACType.AC_ARQC)))
        assertEquals("ARQC", tipoDeAc(ACType.AC_ARQC))
        ReglaDel91.toString() // sus tres métodos privados de `EmvProcess` existen (si no, el objeto no arranca)
    }

    @Test fun `abrio solo con un sondeo que lo prueba`() {
        assertEquals("abrió · VENCIO", textoDeLaReapertura(Result.success(Gano.VENCIO)))
        assertEquals("abrió · ANTENA", textoDeLaReapertura(Result.success(Gano.ANTENA)))
        assertEquals("PARADO (no prueba que abrió)", textoDeLaReapertura(Result.success(Gano.PARADO)))
        assertEquals("OTRO (no prueba que abrió)", textoDeLaReapertura(Result.success(Gano.OTRO)))
        assertEquals("no abrió (IllegalStateException)", textoDeLaReapertura(Result.failure(IllegalStateException())))
    }

    @Test fun `el texto de una medicion terminada solo trae tiempos y codigos`() {
        val m = Medicion(1, ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO, t0 = 1_000, tope = 120_000)
        m.llamadas += Llamada(Paso.SONDEO, 10, 70_000).apply { hasta = 3_010; resultado = "CHIP" }
        m.llamadas += Llamada(Paso.PRIMERA, 3_010, 10_000).apply { hasta = 4_200; resultado = "código 0 · RESULT_REQ_ONLINE · CVM CVM_SIG" }
        m.msLectura = 3_400
        m.nip += "fuera de línea (intentos 3) a los 3500 ms"
        m.nipPedidoA = 3_500
        m.llamadas += Llamada(Paso.SEGUNDA, 4_210, 10_000).apply {
            hasta = 16_210
            resultado = "retorno nativo 0 · código 1 · RESULT_ONLINE_CARD_DENIED · AC AAC · 91: no hay (banco no contestó)"
        }
        m.llamadas += Llamada(Paso.NATIVA, 4_400, 10_000).apply { hasta = 15_900 }
        m.fin = 20_000
        m.desenlace = Desenlace.SUELTO
        assertEquals(
            """
            Medición n.º 1 · sólo chip · cierre: banco no contestó · sin dinero, sin red
            Sondeo (tope 60 s): CHIP · 3000 ms
            Lectura y primera generación: código 0 · RESULT_REQ_ONLINE · CVM CVM_SIG · 1190 ms
              inserción → lectura: 390 ms · lectura → fin (autenticación, CVM, riesgo y primera generación): 800 ms
            Oyente de NIP: fuera de línea (intentos 3) a los 3500 ms
              aviso de NIP → regresó la primera generación: 700 ms
            Segunda generación (paso completo): retorno nativo 0 · código 1 · RESULT_ONLINE_CARD_DENIED · AC AAC · 91: no hay (banco no contestó) · 12000 ms · SIGUIÓ OCUPADA más de 10 s
              EMVCompleteTrans (sólo la llamada nativa): 11500 ms · SIGUIÓ OCUPADA más de 10 s · resto del paso: 500 ms
            Terminada a los 20000 ms · cierre acreditado · lector suelto
            """.trimIndent(),
            textoDeLaMedicion(m, ahora = 21_000),
        )
    }

    @Test fun `el texto dice sigue ocupada, no regreso, cierre pendiente y cuando regreso cada cosa tras Cancelar`() {
        val m = Medicion(2, ModoDeSondeo.CHIP_Y_ANTENA, ModoDeCierre.APROBADO_DE_MENTIRA, t0 = 0, tope = 120_000)
        val segunda = Llamada(Paso.SEGUNDA, 1_000, 10_000)
        val nativa = Llamada(Paso.NATIVA, 1_200, 10_000)
        m.llamadas += segunda
        m.llamadas += nativa
        val antes = textoDeLaMedicion(m, ahora = 5_000)
        assertTrue(antes, antes.contains("Segunda generación (paso completo): … · en curso (4000 ms)"))
        assertTrue(antes, antes.contains("  EMVCompleteTrans (sólo la llamada nativa): en curso (3800 ms)\n"))
        assertTrue(textoDeLaMedicion(m, ahora = 12_000).contains("· SIGUE OCUPADA (11000 ms, más de 10 s)"))
        m.msCancelar = 15_000
        m.vivaAlCancelar = nativa
        m.cancelInput = "bien a los 15002 ms"
        m.stopPolling = "bien a los 15003 ms"
        segunda.abandonada = true
        nativa.abandonada = true
        m.fin = 121_000
        val atorada = textoDeLaMedicion(m, ahora = 121_000)
        assertTrue(atorada, atorada.contains("· NO REGRESÓ en 120 s (ALTO)"))
        assertTrue(
            atorada,
            atorada.contains(
                "Cancelar: a los 15000 ms · cancelInput bien a los 15002 ms · stopPolling bien a los 15003 ms · " +
                    "«EMVCompleteTrans (sólo la llamada nativa)» sigue sin regresar",
            ),
        )
        assertTrue(
            atorada,
            atorada.endsWith(
                "Se dejó de esperar a los 121000 ms · cierre pendiente: el lector sigue apartado hasta que la llamada regrese y se cierre " +
                    "bien; si no regresa, fuerza el cierre de la app (salir de la pantalla no basta) y ábrela",
            ),
        )
        nativa.hasta = 129_000
        segunda.hasta = 130_000
        segunda.resultado =
            "retorno nativo 0 · código 0 · RESULT_ONLINE_APPROVED · AC TC · 91: no se entregó (el SDK lo omite: ni el AIP ni el CDOL2 lo piden)"
        val tarde = textoDeLaMedicion(m, ahora = 130_000)
        assertTrue(tarde, tarde.contains("· 129000 ms · SIGUIÓ OCUPADA más de 10 s y regresó después del tope de 120 s (ALTO)"))
        assertTrue(tarde, tarde.contains("«EMVCompleteTrans (sólo la llamada nativa)» regresó a los 129000 ms"))
        assertTrue(
            tarde,
            tarde.endsWith("Cerrando el lector antes de soltarlo (121000 ms); si se queda aquí, fuerza el cierre de la app (salir de la pantalla no basta) y ábrela"),
        )
        m.desenlace = Desenlace.CIERRE_PENDIENTE
        assertTrue(
            textoDeLaMedicion(m, ahora = 131_000).endsWith(
                "CIERRE PENDIENTE: el lector sigue apartado (la lectura seca y «Medir» se rechazan; «Cobrar» se queda esperando); " +
                    "fuerza el cierre de la app (salir de la pantalla no basta) y ábrela",
            ),
        )
    }

    @Test fun `una medicion completa en orden, con el banco que no contesto, y suelta el lector`() {
        val chip = ChipDeMentira()
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val t = medidor.espera("lector suelto")
        listOf(
            "Medición n.º 1 · sólo chip · cierre: banco no contestó",
            "Tarjeta puesta al empezar (icc.detect): no",
            "Preparar el kernel de contacto: código 0",
            "Sondeo (tope 60 s): CHIP",
            "Lectura y primera generación: código 0 · RESULT_REQ_ONLINE · CVM CVM_SIG",
            "inserción → lectura: ",
            "Códigos: 9F34 410302 · 95 0000008000 · 9B — · 9F33 — · 9F27 80 · 9F17 — · 82 — · 8E — · veredicto del NIP: VERIFICADO",
            "Oyente de NIP: fuera de línea (intentos 3) a los ",
            "  aviso de NIP → regresó la primera generación: ",
            "Segunda generación (paso completo): retorno nativo 0 · código 1 · RESULT_ONLINE_CARD_DENIED · AC AAC · 91: no hay (banco no contestó)",
            "  EMVCompleteTrans (sólo la llamada nativa): ",
            "Retiro de la tarjeta (tope 60 s): retirada",
            "Cierre del lector: todo bien",
            "Segundo sondeo inmediato (0.5 s): abrió · VENCIO · cierre: todo bien",
            "cierre acreditado · lector suelto",
        ).forEach { assertTrue("falta «$it» en:\n$t", it in t) }
        assertFalse(t, "Cierre pendiente" in t)
        assertEquals(OnlineResult.ONLINE_FAILED.toByte(), chip.respuesta!!.onlineResult)
        assertEquals(
            listOf(
                "detect", "prepararContacto", "sondear ICC 60000", "leerChip",
                "tag 9F34", "tag 95", "tag 9B", "tag 9F33", "tag 9F27", "tag 9F17", "tag 82", "tag 8E", "completar",
                "detect", "detect", "detect", "pararSondeo", "cerrarIcc", "sondear ICC 500", "pararSondeo", "cerrarIcc",
            ),
            chip.llamadas.toList(),
        )
        assertNull("el aviso de NIP se quita al regresar la primera generación", medidor.avisoDeNip.value)
        assertTrue("el lector quedó apartado", lector.siguienteFolio(AttemptId.nuevo()))
    }

    @Test fun `el oyente pide el NIP fuera de linea en el teclado seguro, no lo salta, y nunca lee sus bytes`() {
        val m = Medicion(1, ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO, t0 = 1_000, tope = 120_000)
        m.llamadas += Llamada(Paso.PRIMERA, 2_000, 10_000) // para que el texto enseñe las notas del oyente
        var reloj = 4_500L
        val avisos = mutableListOf<Pair<Boolean, Int>>()
        val oyente = OyenteDeMedicion(m, { reloj }) { fueraDeLinea, intentos -> avisos += fueraDeLinea to intentos }
        val nip = byteArrayOf(0, 0xA7.toByte(), 0x5D, 0xE3.toByte()) // bytes que nunca deben salir
        val copia = nip.copyOf()

        assertEquals(RetCode.EMV_OK, oyente.onCardHolderPwd(false, 3, nip))
        assertEquals(3_500L, m.nipPedidoA)
        assertEquals(3_500L, m.ultimoNipA)
        reloj = 9_000
        assertEquals(RetCode.EMV_OK, oyente.onCardHolderPwd(false, 2, nip)) // otro intento: la marca sigue siendo el primer aviso
        assertEquals(3_500L, m.nipPedidoA)
        assertEquals("cada aviso reinicia el reloj del vigilante", 8_000L, m.ultimoNipA)
        assertEquals(RetCode.EMV_USER_CANCEL, oyente.onCardHolderPwd(true, 3, null))

        assertEquals(listOf(true to 3, true to 2, false to 3), avisos)
        assertEquals( // lo único que guarda: si fue en línea, los intentos y la hora
            listOf(
                "fuera de línea (intentos 3) a los 3500 ms",
                "fuera de línea (intentos 2) a los 8000 ms",
                "en línea: no se puede, la medición termina la lectura (intentos 3) a los 8000 ms",
            ),
            m.nip,
        )
        assertArrayEquals("el oyente no escribe en el arreglo del NIP", copia, nip)
        val t = textoDeLaMedicion(m, ahora = 10_000)
        listOf("A75DE3", "a75de3", nip.contentToString(), nip.joinToString(",")).forEach { assertFalse("«$it» en:\n$t", it in t) }
    }

    @Test fun `si la pantalla falla al avisar el NIP el kernel igual recibe su respuesta`() {
        val m = Medicion(1, ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO, t0 = 0, tope = 120_000)
        val oyente = OyenteDeMedicion(m, { 4_500L }) { _, _ -> error("un mensaje que podría traer la tarjeta") }
        assertEquals(RetCode.EMV_OK, oyente.onCardHolderPwd(false, 3, byteArrayOf(0)))
        assertEquals(RetCode.EMV_USER_CANCEL, oyente.onCardHolderPwd(true, 3, null))
        // La falla queda anotada por su clase, nunca por su mensaje.
        assertEquals(List(2) { "la pantalla falló al avisar el NIP: IllegalStateException" }, m.notas)
    }

    @Test fun `el aviso y el tope de la primera generacion se cuentan desde el ultimo aviso de NIP`() {
        val reloj = AtomicLong(0) // reloj falso: el vigilante lo mira cada 100 ms
        val chip = ChipDeMentira()
        val suelta = CountDownLatch(1)
        chip.alLeer = { o ->
            o.showConfirmCard()
            reloj.set(100_000)
            o.onCardHolderPwd(false, 3, byteArrayOf(0)) // el kernel pide el NIP al segundo 100…
            reloj.set(190_000) // …y la persona lo teclea al 190: 190 s desde que empezó, 90 s desde el aviso
            suelta.await(10, TimeUnit.SECONDS)
            Kernel(null, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_OFFLINE_PIN)
        }
        val medidor = MedidorDeChip(chip, lector, reloj::get) // aviso 10 s y tope 120 s
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val esperando = medidor.espera("Lectura y primera generación: … · esperando el NIP en el teclado (")
        assertFalse(esperando, "SIGUE OCUPADA" in esperando)
        Thread.sleep(300) // tres vistazos del vigilante con el reloj en 190 s
        assertFalse(medidor.texto.value, "NO REGRESÓ" in medidor.texto.value)
        suelta.countDown()
        val t = medidor.espera("lector suelto")
        assertFalse(t, "NO REGRESÓ" in t || "ALTO" in t || "Se dejó de esperar" in t)
        assertTrue(t, "Lectura y primera generación: código 0 · RESULT_REQ_ONLINE · CVM CVM_OFFLINE_PIN · 190000 ms" in t)
        assertTrue(t, "  aviso de NIP → regresó la primera generación: 90000 ms" in t)
    }

    @Test fun `mientras el kernel captura el NIP fuera de linea la pantalla dice TECLEA TU NIP y se quita al regresar la primera generacion`() {
        assertEquals("TECLEA TU NIP EN EL TECLADO DE LA TERMINAL", TECLEA_TU_NIP)
        val chip = ChipDeMentira()
        val pidio = CountDownLatch(1)
        val suelta = CountDownLatch(1)
        chip.alLeer = { o ->
            o.showConfirmCard()
            o.onCardHolderPwd(false, 3, byteArrayOf(0))
            pidio.countDown()
            suelta.await(10, TimeUnit.SECONDS) // el kernel sigue en el teclado seguro
            Kernel(null, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_OFFLINE_PIN)
        }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        assertNull(medidor.avisoDeNip.value)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        assertTrue(pidio.await(10, TimeUnit.SECONDS))
        assertEquals(TECLEA_TU_NIP, medidor.avisoDeNip.value)
        medidor.espera("Oyente de NIP: fuera de línea (intentos 3) a los ") // la pantalla lo enseña ya, sin esperar el aviso de 10 s
        suelta.countDown()
        val t = medidor.espera("lector suelto")
        assertNull(medidor.avisoDeNip.value)
        assertTrue(t, "veredicto del NIP: VERIFICADO" in t)
    }

    @Test fun `con NIP en linea la medicion termina la lectura y lo dice`() {
        val chip = ChipDeMentira()
        chip.alLeer = { o -> Kernel(null, o.onCardHolderPwd(true, 3, null), null, null) }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val t = medidor.espera("lector suelto")
        assertTrue(t, "Lectura y primera generación: código ${RetCode.EMV_USER_CANCEL} · — · CVM —" in t)
        assertTrue(t, "Oyente de NIP: en línea: no se puede, la medición termina la lectura (intentos 3) a los " in t)
        assertFalse(t, "aviso de NIP" in t)
        assertTrue("los códigos se leen aunque la lectura regrese con error:\n$t", "Códigos: 9F34 " in t)
        assertFalse(chip.llamadas.toString(), "completar" in chip.llamadas)
        assertNull(medidor.avisoDeNip.value)
    }

    /** Ruling 2: se revisan `src/main` y `src/lector` (los dos los compila la app de laboratorio), no `src/test`. */
    @Test fun `ningun camino del codigo salta el NIP ni lee sus bytes`() {
        val fuentes = listOf(File("src/main"), File("src/lector")).flatMap { r -> r.walk().filter { it.extension in setOf("kt", "java") }.toList() }
        assertTrue("no ve los fuentes", fuentes.any { it.name == "MedicionDeChip.kt" } && fuentes.any { it.name == "PaxDeLaTerminal.kt" })
        assertEquals(emptyList<String>(), fuentes.filter { "EMV_NO_PASSWORD" in it.readText() }.map { it.name })
        // `pinData` sólo en la firma de los oyentes (y en comentarios): nadie lo lee.
        val usos = fuentes.flatMap { f ->
            f.readLines().map(String::trim).filter { "pinData" in it && !it.startsWith("*") && !it.startsWith("/") }.map { "${f.name}: $it" }
        }
        assertTrue(usos.toString(), usos.isNotEmpty() && usos.all { "fun onCardHolderPwd(" in it })
    }

    /**
     * Una tarjeta quedó puesta en la lectura anterior: el vigilante de su aviso consulta la ranura en el hilo del lector, y la medición la
     * usa en el suyo. Detiene con un latch una de esas consultas cuando se toca «Medir».
     */
    @Test fun `la medicion no toca la ranura mientras el lector todavia la consulta`() {
        val pax = PaxDeMentira()
        val consultas = AtomicInteger()
        val enLaConsulta = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        pax.ranura = { if (consultas.incrementAndGet() > 1) { enLaConsulta.countDown(); seguir.await(10, TimeUnit.SECONDS) }; true }
        val lector = LectorPax(pax, object : Red { override fun hayRed() = true }, RelojesDelLector(consultaDeRanuraMs = 2))
        val anterior = AttemptId.nuevo()
        assertTrue(runBlocking { lector.reservar(anterior, Operacion.VENTA, 2_550L, true) })
        lector.soltar(anterior)
        assertTrue(enLaConsulta.await(10, TimeUnit.SECONDS))
        val chip = ChipDeMentira()
        val alCompletar = AtomicInteger()
        chip.alCompletar = { Thread.sleep(50); alCompletar.set(consultas.get()); completadoDe(0, ACType.AC_AAC, null) }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        Thread.sleep(200)
        assertEquals(emptyList<String>(), chip.llamadas)
        seguir.countDown()
        medidor.espera("lector suelto")
        assertEquals("ni una consulta más mientras medía", 2, alCompletar.get())
    }

    @Test fun `una segunda generacion que no regresa aparta el lector, y al regresar se cierra antes de soltarlo`() {
        val chip = ChipDeMentira()
        val suelta = CountDownLatch(1)
        chip.alCompletar = {
            suelta.await(10, TimeUnit.SECONDS)
            completadoDe(0, ACType.AC_TC, false)
        }
        val medidor = MedidorDeChip(chip, lector, ::reloj, aviso = 100, tope = 400)
        medidor.medir(ModoDeSondeo.CHIP_Y_ANTENA, ModoDeCierre.APROBADO_DE_MENTIRA)
        medidor.espera("SIGUE OCUPADA")
        medidor.cancelar()
        val atorada = medidor.espera("Se dejó de esperar")
        assertTrue(atorada, "NO REGRESÓ" in atorada)
        assertTrue(atorada, "«EMVCompleteTrans (sólo la llamada nativa)» sigue sin regresar" in atorada)
        assertFalse("con la llamada viva el lector debe seguir apartado", lector.siguienteFolio(AttemptId.nuevo()))
        assertFalse("con la llamada atorada no se toca el lector", "cerrarIcc" in chip.llamadas)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        medidor.espera("Aviso: no se acepta «Medir»: el lector tiene otro dueño")
        suelta.countDown()
        val tarde = medidor.espera("lector suelto")
        listOf(
            "regresó después del tope de 0 s (ALTO)",
            "AC TC · 91: no se entregó (el SDK lo omite",
            "Cierre pendiente (reintento): todo bien",
            "cancelInput bien a los ",
            "stopPolling bien a los ",
        ).forEach { assertTrue("falta «$it» en:\n$tarde", it in tarde) }
        assertEquals(OnlineResult.ONLINE_APPROVE.toByte(), chip.respuesta!!.onlineResult)
        assertTrue(chip.llamadas.toString(), "prepararAntena" in chip.llamadas && "sondear ICC_PICC 60000" in chip.llamadas)
        assertTrue("se cerró después de la llamada tardía", "cerrarIcc" in chip.llamadas && "cerrarPicc" in chip.llamadas)
        assertFalse("tras una llamada tardía no se sigue con el segundo sondeo", "sondear ICC_PICC 500" in chip.llamadas)
        assertTrue(lector.siguienteFolio(AttemptId.nuevo()))
    }

    @Test fun `un cierre que falla deja el lector apartado con cierre pendiente`() {
        val chip = ChipDeMentira().apply {
            fallaAlCerrarIcc = true
            gano = { Gano.VENCIO }
        }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val t = medidor.espera("CIERRE PENDIENTE")
        listOf(
            "Cierre del lector: falló: icc.close (IllegalStateException)",
            "Segundo sondeo inmediato (0.5 s): abrió · VENCIO · cierre: falló: icc.close (IllegalStateException)",
            "Cierre pendiente (reintento): falló: icc.close (IllegalStateException)",
        ).forEach { assertTrue("falta «$it» en:\n$t", it in t) }
        assertFalse(t, "lector suelto" in t)
        assertFalse("la lectura seca y «Medir» siguen rechazados", lector.siguienteFolio(AttemptId.nuevo()))
    }

    @Test fun `cancelar durante el sondeo no entra al kernel y anota cuando regreso cada cosa`() {
        val chip = ChipDeMentira()
        chip.gano = { n -> if (n == 1) Gano.CHIP.also { check(chip.parado.await(10, TimeUnit.SECONDS)) } else Gano.VENCIO }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP_Y_ANTENA, ModoDeCierre.BANCO_NO_CONTESTO)
        medidor.espera("Sondeo (tope 60 s): … · en curso")
        medidor.cancelar()
        val t = medidor.espera("lector suelto", "stopPolling bien") // el hilo de Cancelar anota su stopPolling a su ritmo
        assertTrue(t, "Sondeo (tope 60 s): CHIP" in t)
        assertTrue(t, "No entró al kernel: se tocó Cancelar" in t)
        assertTrue(
            t,
            Regex("Cancelar: a los \\d+ ms · cancelInput bien a los \\d+ ms · stopPolling bien a los \\d+ ms · «Sondeo \\(tope 60 s\\)» regresó a los \\d+ ms")
                .containsMatchIn(t),
        )
        assertTrue(t, "Segundo sondeo inmediato (0.5 s): abrió · VENCIO · cierre: todo bien" in t)
        assertFalse("cancelado: no se lee el chip", "leerChip" in chip.llamadas)
        assertTrue("el segundo sondeo usa el mismo modo", "sondear ICC_PICC 500" in chip.llamadas)
        assertEquals(2, chip.cuantas("cerrarPicc"))
    }

    @Test fun `el stopPolling de Cancelar no cae en el lector de otro`() {
        val chip = ChipDeMentira()
        val nip = CountDownLatch(1)
        val vence = CountDownLatch(1)
        chip.alCancelarNip = { nip.await(10, TimeUnit.SECONDS) }
        chip.gano = { n -> if (n == 1) Gano.VENCIO.also { vence.await(10, TimeUnit.SECONDS) } else Gano.VENCIO }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        medidor.espera("Sondeo (tope 60 s): … · en curso")
        medidor.cancelar() // su cancelInput se queda esperando
        vence.countDown() // el sondeo vence solo, la medición cierra y suelta el lector
        medidor.espera("lector suelto")
        assertTrue("otro toma el lector", lector.siguienteFolio(AttemptId.nuevo()))
        nip.countDown()
        val t = medidor.espera("stopPolling no se llamó: el lector ya no era de esta medición")
        assertEquals(t, 2, chip.cuantas("pararSondeo")) // sólo los dos cierres de la medición
    }

    @Test fun `si falla preparar la antena no se sondea`() {
        val chip = ChipDeMentira().apply { antena = -1 }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP_Y_ANTENA, ModoDeCierre.BANCO_NO_CONTESTO)
        val t = medidor.espera("lector suelto")
        assertTrue(t, "Preparar el kernel sin contacto: código -1" in t)
        assertTrue(t, "No medible: falló preparar la antena (no se sondeó)" in t)
        assertTrue(t, "Cierre del lector: todo bien" in t)
        assertFalse(chip.llamadas.toString(), chip.llamadas.any { it.startsWith("sondear") })
    }

    @Test fun `un detect que dice sin tarjeta pasado el plazo no es retirada`() {
        val chip = ChipDeMentira().apply {
            puesta = { n -> if (n == 2) false.also { Thread.sleep(300) } else false }
        }
        val medidor = MedidorDeChip(chip, lector, ::reloj, esperaRetiro = 100)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val t = medidor.espera("lector suelto")
        assertTrue(t, "Retiro de la tarjeta (tope 60 s): no la retiraron en 0 s (detect dijo «sin tarjeta» ya vencido el plazo)" in t)
    }

    @Test fun `rechazoDeMentira trae el 8A 05 y no trae autorizacion ni 91`() {
        assertEquals("rechazo con datos de mentira", ModoDeCierre.RECHAZO_DE_MENTIRA.texto)
        val r = respuestaDeMentira(ModoDeCierre.RECHAZO_DE_MENTIRA)
        assertEquals(OnlineResult.ONLINE_DENIAL.toByte(), r.onlineResult)
        assertEquals("3035", hex(r.respCode)) // «05»
        assertEquals(0, r.authData.size + r.authCode.size + r.script.size) // un rechazo no trae ARPC: sin 91
        val chip = ChipDeMentira()
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.RECHAZO_DE_MENTIRA)
        val t = medidor.espera("lector suelto")
        assertTrue(t, "cierre: rechazo con datos de mentira" in t)
        assertTrue(t, "AC AAC · 91: no hay (el rechazo no lo trae)" in t)
        assertEquals("3035", hex(chip.respuesta!!.respCode))
    }

    @Test fun `esperaDelBanco espera 15 s antes de completar, pregunta cada segundo si la tarjeta sigue y completa aunque la retiren`() {
        val reloj = AtomicLong(0) // reloj falso: cada consulta de la tarjeta lo adelanta 1 s
        val consultas = Collections.synchronizedList(mutableListOf<Long>())
        val finDeLaPrimera = AtomicLong(-1)
        val enCompletar = AtomicLong(-1)
        val chip = ChipDeMentira().apply {
            puesta = { n -> if (n == 1) false else (n <= 7).also { consultas += reloj.getAndAdd(1_000) } } // la 8.ª ya no la ve
            alLeer = { o ->
                o.showConfirmCard()
                finDeLaPrimera.set(reloj.get())
                Kernel(null, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_SIG)
            }
            alCompletar = {
                enCompletar.set(reloj.get())
                completadoDe(0, ACType.AC_AAC, null)
            }
        }
        val medidor = MedidorDeChip(chip, lector, reloj::get)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO, esperaDelBancoMs = 15_000)
        val t = medidor.espera("lector suelto")
        assertTrue("${enCompletar.get()} - ${finDeLaPrimera.get()}", enCompletar.get() - finDeLaPrimera.get() >= 15_000)
        assertEquals("una consulta por segundo", (0L until 15_000L step 1_000L).toList(), consultas.filter { it < enCompletar.get() })
        listOf(
            "Medición n.º 1 · sólo chip · cierre: banco no contestó · espera del banco: 15 s · sin dinero, sin red",
            "retirada durante la espera a los 6000 ms",
            "Espera del banco: 15000 ms, icc.detect cada segundo (15 veces)",
            "Segunda generación (paso completo): retorno nativo 0 · código 1 · RESULT_ONLINE_CARD_DENIED · AC AAC · 91: no hay (banco no contestó)",
            "Retiro de la tarjeta (tope 60 s): retirada",
            "cierre acreditado · lector suelto",
        ).forEach { assertTrue("falta «$it» en:\n$t", it in t) }
        assertFalse("una línea por consulta taparía lo demás:\n$t", "Tarjeta puesta en la espera del banco" in t)
    }

    @Test fun `cancelarEnLaEspera corta la espera, no completa con el aprobado y cierra con banco no contesto`() {
        val enLaEspera = CountDownLatch(1)
        val cancelado = CountDownLatch(1)
        val chip = ChipDeMentira().apply {
            puesta = { n ->
                if (n == 2) {
                    enLaEspera.countDown()
                    cancelado.await(10, TimeUnit.SECONDS)
                }
                n >= 2 // nunca la retiran
            }
            alLeer = { o ->
                o.showConfirmCard()
                Kernel(null, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_SIG)
            }
        }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        val antes = reloj()
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.APROBADO_DE_MENTIRA, esperaDelBancoMs = 15_000)
        assertTrue(enLaEspera.await(10, TimeUnit.SECONDS))
        medidor.cancelar()
        cancelado.countDown()
        val t = medidor.espera("lector suelto")
        assertTrue("la espera no se cortó", reloj() - antes < 10_000)
        assertEquals(chip.llamadas.toString(), 1, chip.cuantas("completar"))
        assertEquals(OnlineResult.ONLINE_FAILED.toByte(), chip.respuesta!!.onlineResult)
        assertEquals(0, chip.respuesta!!.authData.size)
        listOf(
            "Cancelar cortó la espera del banco: la segunda generación se cierra con «banco no contestó»",
            "AC AAC · 91: no hay (banco no contestó)",
            "Retiro de la tarjeta (tope 60 s): dejó de esperar: se tocó Cancelar",
            "cierre acreditado · lector suelto",
        ).forEach { assertTrue("falta «$it» en:\n$t", it in t) }
        assertFalse("una sola nota del Cancelar:\n$t", "Cancelar llegó antes de la segunda generación" in t)
    }

    @Test fun `tarjetaPuestaAlEmpezar lo anota y sigue con el sondeo`() {
        val chip = ChipDeMentira().apply { puesta = { n -> n <= 3 } } // ya estaba puesta al tocar «Medir»; se retira después
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val t = medidor.espera("lector suelto")
        assertTrue(t, "Tarjeta puesta al empezar (icc.detect): sí, ya había una tarjeta puesta · " in t)
        assertTrue(t, "Sondeo (tope 60 s): CHIP" in t)
        assertEquals(listOf("detect", "prepararContacto", "sondear ICC 60000", "leerChip"), chip.llamadas.take(4))
    }

    @Test fun `nuncaLaRetiran la medicion lo anota al vencer los 60 s y suelta el lector solo con cierre acreditado`() {
        fun medirSinRetiro(fallaAlCerrar: Boolean): String {
            val reloj = AtomicLong(0) // reloj falso: cada consulta del retiro lo adelanta 10 s
            val chip = ChipDeMentira().apply {
                puesta = { n -> (n > 1).also { if (it) reloj.addAndGet(10_000) } }
                fallaAlCerrarIcc = fallaAlCerrar
            }
            val medidor = MedidorDeChip(chip, lector, reloj::get) // el retiro espera 60 s
            medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
            return medidor.espera(if (fallaAlCerrar) "CIERRE PENDIENTE" else "lector suelto")
        }
        val bien = medirSinRetiro(fallaAlCerrar = false)
        assertTrue(bien, "Retiro de la tarjeta (tope 60 s): no la retiraron en 60 s · " in bien)
        assertTrue(bien, "Cierre del lector: todo bien" in bien)
        val otro = AttemptId.nuevo()
        assertTrue("con cierre acreditado el lector queda libre", lector.siguienteFolio(otro))
        assertTrue(lector.soltarFolio(otro))
        val mal = medirSinRetiro(fallaAlCerrar = true)
        assertTrue(mal, "Retiro de la tarjeta (tope 60 s): no la retiraron en 60 s · " in mal)
        assertFalse("sin cierre acreditado el lector sigue apartado", lector.siguienteFolio(AttemptId.nuevo()))
    }

    @Test fun `cancelarConElNipAbierto llama cancelInput y luego el cierre, y si el kernel nunca regresa el lector queda apartado`() {
        // El teclado seguro se cancela y el kernel regresa: cancelInput antes del cierre, y el lector se suelta.
        val chip = ChipDeMentira()
        val pidio = CountDownLatch(1)
        val cancelInput = CountDownLatch(1)
        chip.alCancelarNip = { cancelInput.countDown() }
        chip.alLeer = { o ->
            o.showConfirmCard()
            o.onCardHolderPwd(false, 3, byteArrayOf(0))
            pidio.countDown()
            cancelInput.await(10, TimeUnit.SECONDS)
            Kernel(null, RetCode.EMV_USER_CANCEL, null, null)
        }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        assertTrue(pidio.await(10, TimeUnit.SECONDS))
        medidor.cancelar()
        val t = medidor.espera("lector suelto")
        val orden = chip.llamadas.toList()
        assertTrue(orden.toString(), orden.indexOf("cancelarNip") in 0 until orden.indexOf("cerrarIcc"))
        assertFalse(orden.toString(), "completar" in orden)
        assertTrue(t, "Lectura y primera generación: código ${RetCode.EMV_USER_CANCEL} · " in t)
        assertTrue(t, "cancelInput bien a los " in t)
        assertNull(medidor.avisoDeNip.value)

        // El kernel nunca regresa: cierre pendiente y el folio no se suelta.
        val colgado = ChipDeMentira()
        val pidio2 = CountDownLatch(1)
        val nunca = CountDownLatch(1)
        colgado.alLeer = { o ->
            o.showConfirmCard()
            o.onCardHolderPwd(false, 3, byteArrayOf(0))
            pidio2.countDown()
            nunca.await()
            Kernel(null, RetCode.EMV_USER_CANCEL, null, null)
        }
        val atorado = MedidorDeChip(colgado, lector, ::reloj, aviso = 100, tope = 400)
        atorado.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        assertTrue(pidio2.await(10, TimeUnit.SECONDS))
        atorado.cancelar()
        val p = atorado.espera("Se dejó de esperar", "cancelInput bien a los ")
        assertTrue(p, "«Lectura y primera generación» sigue sin regresar" in p)
        assertTrue(
            p,
            p.endsWith(
                "cierre pendiente: el lector sigue apartado hasta que la llamada regrese y se cierre bien; si no regresa, fuerza el cierre de " +
                    "la app (salir de la pantalla no basta) y ábrela",
            ),
        )
        assertTrue("cancelarNip" in colgado.llamadas)
        assertFalse("con el kernel colgado no se toca el lector", "cerrarIcc" in colgado.llamadas)
        assertFalse("el folio no se suelta", lector.siguienteFolio(AttemptId.nuevo()))
        nunca.countDown() // para no dejar el hilo colgado al terminar la prueba
    }

    @Test fun `F1 el oyente no pide el NIP si la medicion ya se cancelo`() {
        val m = Medicion(1, ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO, t0 = 1_000, tope = 120_000)
        m.cancelada = true
        val avisos = mutableListOf<Pair<Boolean, Int>>()
        val oyente = OyenteDeMedicion(m, { 4_500L }) { fueraDeLinea, intentos -> avisos += fueraDeLinea to intentos }
        assertEquals(RetCode.EMV_USER_CANCEL, oyente.onCardHolderPwd(false, 3, byteArrayOf(0)))
        assertEquals(RetCode.EMV_USER_CANCEL, oyente.onCardHolderPwd(true, 2, null))
        assertEquals("sin el aviso grande", emptyList<Pair<Boolean, Int>>(), avisos)
        assertNull(m.nipPedidoA)
        assertNull("tampoco reinicia el reloj del vigilante", m.ultimoNipA)
        assertEquals(
            listOf(
                "no se pidió: ya se había tocado Cancelar (intentos 3) a los 3500 ms",
                "no se pidió: ya se había tocado Cancelar (intentos 2) a los 3500 ms",
            ),
            m.nip,
        )
    }

    @Test fun `F2 un Cancelar entre el fin de la espera del banco y la segunda generacion la cierra con banco no contesto`() {
        listOf(ModoDeCierre.APROBADO_DE_MENTIRA, ModoDeCierre.RECHAZO_DE_MENTIRA).forEach { elegido ->
            val reloj = AtomicLong(0) // cada consulta de la tarjeta lo adelanta 1 s: la espera termina por tiempo, no por Cancelar
            val chip = ChipDeMentira().apply {
                puesta = { n -> (n > 1).also { if (it) reloj.addAndGet(1_000) } } // nunca la retiran
                alLeer = { o ->
                    o.showConfirmCard()
                    Kernel(null, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_SIG)
                }
            }
            lateinit var medidor: MedidorDeChip
            // En el hilo del kernel, después de que la espera terminó sola y justo antes de decidir con qué se completa.
            medidor = MedidorDeChip(chip, lector, reloj::get, antesDeCompletar = { medidor.cancelar() })
            medidor.medir(ModoDeSondeo.CHIP, elegido, esperaDelBancoMs = 15_000)
            val t = medidor.espera("lector suelto")
            assertEquals(t, 1, chip.cuantas("completar"))
            assertEquals("$elegido:\n$t", OnlineResult.ONLINE_FAILED.toByte(), chip.respuesta!!.onlineResult)
            assertEquals(t, 0, chip.respuesta!!.authData.size + chip.respuesta!!.respCode.size + chip.respuesta!!.authCode.size)
            listOf(
                "Espera del banco: 15000 ms, icc.detect cada segundo (15 veces)",
                "Cancelar llegó antes de la segunda generación: se cierra con «banco no contestó»",
                "AC AAC · 91: no hay (banco no contestó)", // el texto usa el cierre que de verdad se usó
            ).forEach { assertTrue("falta «$it» en:\n$t", it in t) }
            assertFalse(t, "Cancelar cortó la espera del banco" in t)
        }
    }

    @Test fun `F3 Medir se rechaza mientras el Cancelar de la medicion anterior no ha regresado`() {
        val chip = ChipDeMentira()
        val nip = CountDownLatch(1)
        val vence = CountDownLatch(1)
        chip.alCancelarNip = { nip.await(10, TimeUnit.SECONDS) } // el cancelInput nativo tarda
        chip.gano = { n -> if (n == 1) Gano.VENCIO.also { vence.await(10, TimeUnit.SECONDS) } else Gano.VENCIO }
        val medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        medidor.espera("Sondeo (tope 60 s): … · en curso")
        medidor.cancelar()
        vence.countDown() // la medición A termina y suelta el lector con su Cancelar todavía adentro
        medidor.espera("lector suelto")
        fun sondeos() = synchronized(chip.llamadas) { chip.llamadas.count { it.startsWith("sondear") || it == "leerChip" } }
        val antes = sondeos()
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        medidor.espera(
            "Aviso: no se acepta «Medir»: el «Cancelar» de la medición anterior no ha regresado; si no regresa, fuerza el cierre de la app y ábrela",
        )
        assertEquals(chip.llamadas.toString(), antes, sondeos())
        nip.countDown()
        val regreso = medidor.espera("stopPolling no se llamó: el lector ya no era de esta medición")
        assertFalse("R3: el aviso se quita cuando el Cancelar regresa:\n$regreso", "no ha regresado" in regreso)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val b = medidor.espera("Medición n.º 2", "lector suelto")
        assertTrue(b, sondeos() > antes)
    }

    @Test fun `F3 una pantalla rezagada nunca dice a la vez que el Cancelar regreso y que no ha regresado`() {
        val chip = ChipDeMentira()
        val nip = CountDownLatch(1)
        val vence = CountDownLatch(1)
        val soltarLector = CountDownLatch(1)
        lateinit var hiloDeCancelar: Thread
        chip.alCancelarNip = {
            hiloDeCancelar = Thread.currentThread()
            nip.await(10, TimeUnit.SECONDS)
        }
        chip.gano = { Gano.VENCIO.also { vence.await(10, TimeUnit.SECONDS) } }
        val prueba = Thread.currentThread()
        var armado = false
        var llego = false
        val medidor = MedidorDeChip(chip, lector, {
            // Dentro de un `publicar()` de esta prueba: no sigue hasta que el Cancelar terminó y espera su turno para publicar.
            if (armado && Thread.currentThread() === prueba) {
                armado = false
                soltarLector.countDown()
                val limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!llego && System.nanoTime() < limite) {
                    llego = hiloDeCancelar.state == Thread.State.BLOCKED && hiloDeCancelar.stackTrace.any { it.methodName == "publicar" }
                }
            }
            reloj()
        })
        val vistos = Collections.synchronizedList(mutableListOf<String>())
        val mirando = CoroutineScope(Dispatchers.Unconfined).launch { medidor.texto.collect { vistos += it } } // cada texto, sin perder uno
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        medidor.espera("Sondeo (tope 60 s): … · en curso")
        medidor.cancelar()
        vence.countDown()
        medidor.espera("lector suelto")
        val otro = AttemptId.nuevo()
        assertTrue(lector.siguienteFolio(otro))
        val apartado = CountDownLatch(1)
        thread(isDaemon = true) {
            lector.siEsDueno(otro) {
                apartado.countDown()
                soltarLector.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(apartado.await(10, TimeUnit.SECONDS))
        nip.countDown()
        medidor.espera("cancelInput bien") // ya publicó; ahora espera el candado del lector para decidir su stopPolling
        armado = true
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO) // rechazado: pone el aviso y publica
        val regreso = medidor.espera("stopPolling no se llamó")
        mirando.cancel()
        assertTrue("el Cancelar no llegó a esperar su turno: la prueba no midió nada", llego)
        assertFalse(regreso, "no ha regresado" in regreso)
        synchronized(vistos) {
            assertEquals(emptyList<String>(), vistos.filter { "stopPolling no se llamó" in it && "no ha regresado" in it })
        }
    }

    @Test fun `F4 una lectura que no regresa tras el aviso de NIP quita el aviso y pide forzar el cierre de la app`() {
        val chip = ChipDeMentira()
        val pidio = CountDownLatch(1)
        val nunca = CountDownLatch(1)
        chip.alLeer = { o ->
            o.showConfirmCard()
            o.onCardHolderPwd(false, 3, byteArrayOf(0))
            pidio.countDown()
            nunca.await(10, TimeUnit.SECONDS)
            Kernel(null, RetCode.EMV_USER_CANCEL, null, null)
        }
        val medidor = MedidorDeChip(chip, lector, ::reloj, aviso = 100, tope = 400)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        assertTrue(pidio.await(10, TimeUnit.SECONDS))
        assertEquals(TECLEA_TU_NIP, medidor.avisoDeNip.value)
        val t = medidor.espera("Se dejó de esperar")
        assertNull("la medición ya no espera el teclado", medidor.avisoDeNip.value)
        assertTrue(t, t.endsWith("; si no regresa, fuerza el cierre de la app (salir de la pantalla no basta) y ábrela"))
        nunca.countDown()
    }

    @Test fun `F5 y F6 los codigos se leen aunque la primera generacion regrese con error, y no dicen SIN_NIP si la tarjeta pidio el NIP`() {
        fun medir(pideNip: Boolean): Pair<String, ChipDeMentira> {
            val chip = ChipDeMentira().apply {
                tags = mapOf(0x9F34 to byteArrayOf(0x1E, 0x03, 0x00), 0x95 to ByteArray(5)) // el kernel terminó en firma
                alLeer = { o ->
                    o.showConfirmCard()
                    if (pideNip) o.onCardHolderPwd(false, 3, byteArrayOf(0))
                    Kernel(null, RetCode.EMV_TIME_OUT, null, null) // el NIP venció
                }
            }
            val medidor = MedidorDeChip(chip, lector, ::reloj)
            medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.APROBADO_DE_MENTIRA)
            return medidor.espera("lector suelto") to chip
        }
        val (conNip, chip) = medir(pideNip = true)
        assertTrue(conNip, "Lectura y primera generación: código ${RetCode.EMV_TIME_OUT} · " in conNip)
        assertTrue(
            conNip,
            "Códigos: 9F34 1E0300 · 95 0000000000 · 9B — · 9F33 — · 9F27 — · 9F17 — · 82 — · 8E — · veredicto del NIP: DESCONOCIDO" in conNip,
        )
        assertFalse("con error no hay segunda generación: ${chip.llamadas}", "completar" in chip.llamadas)
        val (sinNip, _) = medir(pideNip = false)
        assertTrue(sinNip, "· veredicto del NIP: SIN_NIP" in sinNip)
    }

    @Test fun `F7 la segunda generacion solo afirma lo que midio`() {
        val fallo = completadoDe(-11, ACType.AC_TC, null)
        assertNull("sin EMV_OK no hay criptograma que valga", fallo.ac)
        assertEquals(-11, fallo.retNativo)
        assertEquals("AAC", completadoDe(0, ACType.AC_AAC, false).ac)
        fun medir(cierre: ModoDeCierre, c: Completado): String {
            val chip = ChipDeMentira().apply { alCompletar = { c } }
            val medidor = MedidorDeChip(chip, lector, ::reloj)
            medidor.medir(ModoDeSondeo.CHIP, cierre)
            return medidor.espera("lector suelto")
        }
        val t = medir(ModoDeCierre.BANCO_NO_CONTESTO, fallo)
        assertTrue(
            t,
            "Segunda generación (paso completo): retorno nativo -11 · la llamada falló: no hay resultado ni criptograma que valgan · " +
                "91: no hay (banco no contestó) · " in t,
        )
        // R2: un cierre fallido no acredita un rechazo de la tarjeta ni un criptograma.
        assertFalse(t, "RESULT_ONLINE_CARD_DENIED" in t)
        val segunda = t.lines().first { it.startsWith("Segunda generación (paso completo):") }
        assertFalse(segunda, "AC " in segunda)
        val carga = medir(ModoDeCierre.APROBADO_DE_MENTIRA, completadoDe(0, ACType.AC_TC, true, listOf("8A (código -5)")))
        assertTrue(
            carga,
            "retorno nativo 0 · código 0 · RESULT_ONLINE_APPROVED · AC TC · 91: cargado al kernel · EMVSetTLVData falló: 8A (código -5) · " in carga,
        )
        // R5: el 91 que no se pudo cargar no dice «cargado».
        val sin91 = medir(ModoDeCierre.APROBADO_DE_MENTIRA, completadoDe(0, ACType.AC_TC, true, listOf("91 (código -6)")))
        assertTrue(sin91, "91: no se pudo cargar al kernel · EMVSetTLVData falló: 91 (código -6) · " in sin91)
        assertFalse(sin91, "91: cargado al kernel" in sin91)
    }

    @Test fun `R1 el oyente no pide el NIP si la medicion ya dejo de esperar una llamada`() {
        val m = Medicion(1, ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO, t0 = 1_000, tope = 120_000)
        m.llamadas += Llamada(Paso.PRIMERA, 0, 10_000).apply { abandonada = true }
        val avisos = mutableListOf<Pair<Boolean, Int>>()
        val oyente = OyenteDeMedicion(m, { 4_500L }) { fueraDeLinea, intentos -> avisos += fueraDeLinea to intentos }
        assertEquals(RetCode.EMV_USER_CANCEL, oyente.onCardHolderPwd(false, 3, byteArrayOf(0)))
        assertEquals("sin el aviso grande", emptyList<Pair<Boolean, Int>>(), avisos)
        assertNull(m.nipPedidoA)
        assertNull("tampoco reinicia el reloj del vigilante", m.ultimoNipA)
        assertTrue("R4: la tarjeta sí lo pidió", m.tarjetaPidioNip)
        assertEquals(listOf("no se pidió: la medición ya había dejado de esperar (intentos 3) a los 3500 ms"), m.nip)
    }

    @Test fun `R4 el veredicto sabe que la tarjeta pidio el NIP aunque la medicion lo haya cancelado`() {
        lateinit var medidor: MedidorDeChip
        val chip = ChipDeMentira().apply {
            tags = mapOf(0x9F34 to byteArrayOf(0x1E, 0x03, 0x00), 0x95 to ByteArray(5)) // el kernel terminó en firma
            alLeer = { o ->
                o.showConfirmCard()
                medidor.cancelar() // Cancelar llega antes de que la tarjeta pida el NIP
                o.onCardHolderPwd(false, 3, byteArrayOf(0))
                Kernel(null, RetCode.EMV_USER_CANCEL, null, null)
            }
        }
        medidor = MedidorDeChip(chip, lector, ::reloj)
        medidor.medir(ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO)
        val t = medidor.espera("lector suelto")
        assertTrue(t, "no se pidió: ya se había tocado Cancelar (intentos 3)" in t)
        assertTrue(t, "· veredicto del NIP: DESCONOCIDO" in t)
        assertFalse(t, "SIN_NIP" in t)
    }
}
