package com.avoqado.cobropropio.recorrido

import com.avoqado.cobropropio.blumon.ArmadoDelMensaje
import com.avoqado.cobropropio.blumon.CatalogoDeRechazos
import com.avoqado.cobropropio.blumon.Clasificador
import com.avoqado.cobropropio.blumon.ClienteBlumon
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.blumon.DesenlaceDeVenta
import com.avoqado.cobropropio.blumon.MaterialDukpt
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.con
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.red.Endpoints
import com.avoqado.cobropropio.red.EnvioUnico
import com.avoqado.cobropropio.red.LimitesDelEnvio
import com.avoqado.cobropropio.red.Respuesta
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom
import java.util.Properties
import kotlin.time.Duration.Companion.seconds

/**
 * hz:2de177a6:D3: los rechazos de verdad contra el SANDBOX de Blumon, sin tarjeta y sin dinero. El sandbox aprueba unos números de
 * prueba PUBLICADOS y rechaza otros, cada uno con su código: así se mide el sobre de un rechazo y se comprueba que la regla lo atrapa.
 *
 * Se salta sin `COBRO_PROPIO_SANDBOX_FILE` (el archivo de `SesionSandboxTest`; cada corrida pide llaves nuevas para SU cuenta). En
 * `COBRO_PROPIO_EVIDENCIA` escribe la forma de cada sobre: rutas, tipos y largos, nunca valores.
 */
class RechazosSandboxTest {

    /** Número de prueba publicado ⇒ lo que contesta el sandbox (`null` = lo aprueba). Medido el 22-dic. */
    private val tarjetas = listOf(
        "4000000000000002" to "05", "4000000000009995" to "51", "4000000000000069" to "54", "4000000000000119" to "12",
        "4000000000009979" to "43", "4000000000006975" to "61", "4000000000009987" to "56", "4242424242424242" to null,
        "2223003122003222" to "56", "5105105105105100" to "12", "5555555555554444" to null,
        "371449635398431" to "56", "378282246310005" to null,
    )

    private val notas = StringBuilder()

    @Test fun `el sandbox rechaza y el motor lo dice con su motivo`() {
        val ruta = System.getenv("COBRO_PROPIO_SANDBOX_FILE")
        assumeTrue("sin COBRO_PROPIO_SANDBOX_FILE", !ruta.isNullOrBlank() && File(ruta).isFile)
        val visto = try {
            vender(Properties().apply { File(ruta!!).inputStream().use { load(it) } })
        } finally {
            System.getenv("COBRO_PROPIO_EVIDENCIA")?.takeIf { it.isNotBlank() }?.let { File(it).writeText(notas.toString()) }
        }
        val leyenda = CatalogoDeRechazos.BLUMON::leyenda
        assertEquals(tarjetas.map { (pan, codigo) -> pan.takeLast(4) to (codigo?.let { "$it ${leyenda(it)}" } ?: "Aprobada") }, visto)
    }

    private fun vender(p: Properties): List<Pair<String, String>> = runBlocking {
        fun dato(k: String) = p.getProperty(k).orEmpty()
        val identidad = Identidad(dato("comercio"), dato("posId"), dato("serie"), dato("serie"), "A910S", "cobropropio", Ambiente.SANDBOX)
        val envio = EnvioUnico(Endpoints.SANDBOX) { System.nanoTime() / 1_000_000 }
        val cliente = ClienteBlumon(Endpoints.SANDBOX, envio, CredencialDelCliente(dato("usuario"), dato("contrasena")), identidad, SecureRandom())
        val sesion = cliente.iniciarSesion(20.seconds)
        assertNotNull("sin sesión en el sandbox (no se imprime por qué)", sesion)
        val armado = ArmadoDelMensaje(identidad)
        val sinPrisa = LimitesDelEnvio(LimitesDelEnvio.NUNCA, LimitesDelEnvio.NUNCA, LimitesDelEnvio.NUNCA)

        tarjetas.mapIndexed { i, (pan, _) ->
            val id = AttemptId.nuevo()
            val l = lectura(pan).toque(i + 2)
            val contador = sesion!!.ultimoContadorDeBlumon + 256 + i
            val cuerpo = sesion.material.usar { ipek, ksn ->
                armado.venta(id, IMPORTE, l, if (armado.necesitaDukpt(l)) MaterialDukpt(ipek.copyOf(), ksn.copyOf(), contador) else null, meses = null)
            }!!
            val r = cliente.cobrar(sesion, cuerpo, 25.seconds, sinPrisa)
            notas.appendLine("\n## …${pan.takeLast(4)} · ${(r as? Respuesta.Http)?.codigo}")
            if (r is Respuesta.Http) anotar("", JsonParser.parseString(cuerpoDe(r)), id.valor)
            val d = Clasificador.venta(r, Clasificador.Esperado(id, IMPORTE, pan, Ambiente.SANDBOX), CatalogoDeRechazos.BLUMON)
            pan.takeLast(4) to when (d) {
                is DesenlaceDeVenta.Rechazada -> "${d.codigo} ${d.leyenda}"
                is DesenlaceDeVenta.Aprobada -> "Aprobada"
                else -> d::class.simpleName.orEmpty()
            }
        }.also { sesion!!.material.close() }
    }

    private fun lectura(pan: String): Lectura = when (pan.first()) {
        '4' -> LecturasDePrueba.visaPlasticoVenta(IMPORTE)
        '3' -> LecturasDePrueba.amexPlasticoVenta(IMPORTE)
        else -> LecturasDePrueba.mastercardPlasticoVenta(IMPORTE)
    }.con(tags = mapOf(0x57 to LecturasDePrueba.banda(pan)))

    /** Sólo para medir FORMAS: el cuerpo nunca se imprime ni se guarda. */
    private fun cuerpoDe(r: Respuesta.Http) = Respuesta.Http::class.java.getDeclaredField("cuerpo").apply { isAccessible = true }.get(r) as String

    private fun anotar(ruta: String, e: JsonElement, eco: String) {
        if (e.isJsonObject) return e.asJsonObject.entrySet().forEach { (k, v) -> anotar("$ruta.$k", v, eco) }
        val v = if (e.isJsonPrimitive) e.asString else ""
        val que = when {
            !e.isJsonPrimitive -> if (e.isJsonNull) "null" else "lista"
            e.asJsonPrimitive.isBoolean -> v
            v == eco -> "nuestro folio"
            ruta.endsWith(".code") || ruta.endsWith(".httpStatusCode") -> "«${v.take(6)}»"
            else -> v.take(60).replace(Regex("[0-9]"), "9").replace(Regex("\\p{Lu}"), "A").replace(Regex("\\p{Ll}"), "a")
        }
        notas.appendLine("${ruta.drop(1)}: ${if (e.isJsonPrimitive && e.asJsonPrimitive.isNumber) "número " else ""}$que")
    }

    private companion object {
        const val IMPORTE = 100L
    }
}
