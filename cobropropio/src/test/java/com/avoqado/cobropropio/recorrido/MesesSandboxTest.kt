package com.avoqado.cobropropio.recorrido

import com.avoqado.cobropropio.blumon.ArmadoDelMensaje
import com.avoqado.cobropropio.blumon.CatalogoDeRechazos
import com.avoqado.cobropropio.blumon.ClaseDelReverso
import com.avoqado.cobropropio.blumon.Clasificador
import com.avoqado.cobropropio.blumon.ClienteBlumon
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.blumon.CuerpoCongelado
import com.avoqado.cobropropio.blumon.DesenlaceDeVenta
import com.avoqado.cobropropio.blumon.MaterialDukpt
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.con
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.red.Endpoints
import com.avoqado.cobropropio.red.EnvioUnico
import com.avoqado.cobropropio.red.Escalar
import com.avoqado.cobropropio.red.Respuesta
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom
import java.util.Properties
import kotlin.time.Duration.Companion.seconds

/**
 * Bloque 3 (hz:4583764e:D3): la venta a meses contra el SANDBOX de Blumon TPV, sin tarjeta y sin dinero, con el mensaje que arma el motor,
 * una lectura de chip y números de prueba PUBLICADOS. Mide lo que no se puede suponer: que lo aprobado a meses venga con la forma de lo de
 * contado (con otra, el clasificador podría dudar y el motor reversaría una venta buena) y que su reverso, que va sin `promotion`, se confirme.
 *
 * Se salta sin `COBRO_PROPIO_SANDBOX_FILE` (el archivo de `SesionSandboxTest`; cada corrida pide llaves nuevas para SU cuenta). En
 * `COBRO_PROPIO_EVIDENCIA` escribe de cada venta y de cada reverso el folio, para buscarla en el portal, lo que [dijo] Blumon y la forma del
 * sobre: rutas, tipos y largos. Nunca un dato de la tarjeta, una llave, un token ni el cuerpo. Mientras la cuenta no tenga planes truena
 * diciendo `TX_005`: es el aviso de que Blumon no los ha activado.
 *
 * Se corre aparte de `RecorridoSandboxTest`: las dos escriben en `COBRO_PROPIO_EVIDENCIA` y la última borra lo de la otra.
 */
class MesesSandboxTest {

    private class Tarjeta(val marca: Marca, val pan: String, val aid: String, val plazos: List<Int>)

    private val tarjetas = listOf(
        Tarjeta(Marca.MASTERCARD, LecturasDePrueba.PAN_MASTERCARD, "A0000000041010", SolicitudDeVenta.PLAZOS),
        Tarjeta(Marca.VISA, "4242424242424242", "A0000000031010", listOf(3)),
        Tarjeta(Marca.AMEX, LecturasDePrueba.PAN_AMEX, "A000000025010801", listOf(3)),
    )

    private val notas = StringBuilder()
    private val problemas = mutableListOf<String>()

    @Test fun `msi25 a meses Blumon aprueba con la misma forma que de contado y confirma el reverso`() {
        val ruta = System.getenv("COBRO_PROPIO_SANDBOX_FILE")
        assumeTrue("sin COBRO_PROPIO_SANDBOX_FILE", !ruta.isNullOrBlank())
        check(File(ruta!!).isFile) { "COBRO_PROPIO_SANDBOX_FILE no apunta a un archivo" }
        try {
            medir(Properties().apply { File(ruta).inputStream().use { load(it) } })
        } finally {
            System.getenv("COBRO_PROPIO_EVIDENCIA")?.takeIf { it.isNotBlank() }?.let { File(it).writeText(notas.toString()) }
        }
        assertTrue(problemas.joinToString("\n"), problemas.isEmpty())
    }

    private fun medir(p: Properties) = runBlocking {
        fun dato(k: String) = p.getProperty(k).orEmpty()
        val identidad = Identidad(dato("comercio"), dato("posId"), dato("serie"), dato("serie"), "A910S", "cobropropio", Ambiente.SANDBOX)
        val envio = EnvioUnico(Endpoints.SANDBOX) { System.nanoTime() / 1_000_000 }
        val cliente = ClienteBlumon(Endpoints.SANDBOX, envio, CredencialDelCliente(dato("usuario"), dato("contrasena")), identidad, SecureRandom())
        val armado = ArmadoDelMensaje(identidad)
        val sesion = checkNotNull(cliente.iniciarSesion(20.seconds)) { "sin sesión en el sandbox (no se imprime por qué)" }
        var n = 0

        /**
         * Vende y reversa, también si quedó en duda. Regresa la forma de lo que contestó Blumon, sin largos; `null` si no hay qué comparar: dijo
         * que no, tronó, no contestó o la venta no salió. Límite: un código «no sé» (68, 91, 96) con `status` en `false` cuenta aquí como un
         * «no» y se queda sin reverso; el motor sí lo reversa.
         */
        suspend fun vender(t: Tarjeta, meses: Int?): Set<String>? {
            val nombre = "${t.marca} ${meses?.let { "a $it meses" } ?: "de contado"}"
            val id = AttemptId.nuevo()
            val i = n++
            val lectura = LecturasDePrueba.mastercardChipVenta(IMPORTE)
                .con(kernel = t.marca, tags = mapOf(0x57 to LecturasDePrueba.banda(t.pan), 0x84 to t.aid)).toque(i + 2)
            val cuerpo = sesion.material.usar { ipek, ksn ->
                val contador = sesion.ultimoContadorDeBlumon + 256 + i
                armado.venta(id, IMPORTE, lectura, if (armado.necesitaDukpt(lectura)) MaterialDukpt(ipek.copyOf(), ksn.copyOf(), contador) else null, meses)
            }!!
            val esperado = Clasificador.Esperado(id, IMPORTE, t.pan, Ambiente.SANDBOX)

            val venta = cliente.cobrar(sesion, cuerpo, ESPERA, envio.hastaSuEspera(ESPERA))
            anotar(nombre, id, venta)
            val desenlace = Clasificador.venta(venta, esperado, CatalogoDeRechazos.BLUMON)
            if (desenlace !is DesenlaceDeVenta.Aprobada) problemas += "$nombre: ${desenlace::class.simpleName} · ${dijo(venta)}"
            // Sólo un «no» de Blumon, o lo que no salió, se queda sin reverso: una duda puede ser una venta aprobada. Un «no» trae un código
            // que el clasificador lee; `E_000` no lo es: Blumon tronó.
            val sobre = (venta as? Respuesta.Http)?.sobre()
            if (desenlace == DesenlaceDeVenta.NoEnviada || (sobre?.status == false && sobre.codigoDeError != null)) return null
            val reverso = cliente.reversar(CuerpoCongelado(cuerpo, sesion.token), ESPERA, envio.hastaSuEspera(ESPERA)) {}
            anotar("reverso de $nombre", id, reverso)
            val clase = Clasificador.reverso(reverso, esperado)
            if (clase !is ClaseDelReverso.Confirmado) problemas += "reverso de $nombre: ${clase::class.simpleName} · ${dijo(reverso)}"
            return forma(venta).mapTo(HashSet()) { it.replace(LARGO, "") }.takeIf { it.isNotEmpty() && sobre?.status != false }
        }

        sesion.material.use {
            for (t in tarjetas) {
                val deContado = vender(t, null)
                for (m in t.plazos) {
                    val aMeses = vender(t, m)
                    if (deContado == null || aMeses == null || aMeses == deContado) continue
                    problemas += "${t.marca} a $m meses: otra forma que de contado · de más ${aMeses - deContado} · de menos ${deContado - aMeses}"
                }
            }
        }
    }

    private fun anotar(nombre: String, id: AttemptId, r: Respuesta) {
        notas.appendLine("\n## $nombre · folio ${id.valor} · ${dijo(r)}")
        forma(r).forEach(notas::appendLine)
    }

    /** `ruta:tipo:largo` de cada campo, como lo da el lector del motor: nunca un valor. */
    private fun forma(r: Respuesta): List<String> = (r as? Respuesta.Http)?.apariciones()?.forma()?.split("; ").orEmpty()

    /**
     * Lo que contestó Blumon: su código, su texto y si trae otro importe. Un código que el clasificador no lee (`E_000`) sale sólo si tiene
     * forma de código. Del texto, la primera línea y 80 caracteres, con cada palabra que lleve un dígito tapada entera: ahí podría venir un
     * dato de la tarjeta, una llave o un token.
     */
    private fun dijo(r: Respuesta): String {
        if (r !is Respuesta.Http) return r.toString()
        val a = r.apariciones()
        val codigo = r.sobre()?.codigoDeError
            ?: a?.en("error", "code")?.let { (it as? Escalar.Texto)?.v?.takeIf(CODIGO::matches) ?: "código callado" }
        val texto = (a?.en("error", "description") as? Escalar.Texto)?.v?.trim()?.lines()?.first()
            ?.replace(PALABRA) { p -> if (p.value.any(Char::isDigit)) "#".repeat(p.value.length) else p.value }?.take(80)
        val otroImporte = "otro importe".takeIf { r.sobre()?.importesCentavos.orEmpty().any { it != IMPORTE } }
        return listOfNotNull("HTTP ${r.codigo}", codigo, texto, otroImporte).joinToString(" ")
    }

    private companion object {
        /** De prueba, y grande a propósito: un plan puede pedir un mínimo, y ese «no» se confundiría con el de una cuenta sin planes. */
        const val IMPORTE = 300_000L
        val ESPERA = 25.seconds
        val LARGO = Regex(":[0-9]+$")
        val CODIGO = Regex("^[A-Z]{1,4}_?[0-9]{3}$|^[0-9A-Z]{2}$")
        val PALABRA = Regex("\\S+")
    }
}
