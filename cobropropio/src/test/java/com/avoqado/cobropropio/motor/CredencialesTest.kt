package com.avoqado.cobropropio.motor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.blumon.CatalogoDeRechazos
import com.avoqado.cobropropio.blumon.CuerpoCongelado
import com.avoqado.cobropropio.blumon.CuerpoDeBlumon
import com.avoqado.cobropropio.blumon.PuertoBlumon
import com.avoqado.cobropropio.blumon.SesionBlumon
import com.avoqado.cobropropio.blumon.TokenDeBlumon
import com.avoqado.cobropropio.cripto.hexABytes
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.EventoDeCobro.PorConfirmar
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDatabase
import com.avoqado.cobropropio.privacidad.HuellaHmac
import com.avoqado.cobropropio.red.LimitesDelEnvio
import com.avoqado.cobropropio.red.Respuesta
import com.avoqado.cobropropio.servidor.AcuseDelResultado
import com.avoqado.cobropropio.servidor.ColaDeResultados
import com.avoqado.cobropropio.servidor.ResultadoDelReverso
import com.avoqado.cobropropio.servidor.ReversoDelServidor
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.After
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
import java.io.File
import java.time.Instant
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration

/**
 * Task 14 (§4, pasos 2, 7, 11 y 12; §8.6): las credenciales. El token se revisa con la terminal quieta (paso 2: vale ≥ 120 s y no
 * está en `tokensMalos`; sin `expires_in`, 23 h) y otra vez antes del CAS (paso 7: ≥ 60 s, si no se renueva con las reglas del
 * paso 2), y nunca se renueva después del CAS. Un 401/403 de la venta la deja incierta sin compromiso ni vueltas; uno de una
 * vuelta corta las vueltas (L3). Dobles de Blumon, del lector y del SERVIDOR; la libreta real y el tiempo virtual.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CredencialesTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val pared = Instant.parse("2026-12-08T18:00:00Z")
    private val abiertas = mutableListOf<LibretaDatabase>()
    private val identidad = Identidad("AVOQADO", "388", "1234567890", "9000000001", "A910S", "fase2", Ambiente.SANDBOX)

    @After fun cerrar() {
        abiertas.forEach { if (it.isOpen) it.close() }
    }

    private class Lector(private val bitacora: MutableList<String>) : LectorDeTarjeta {
        var lecturas = 0
        /** Lo que pasa mientras el cliente acerca la tarjeta (1 s): la prueba puede mover el reloj del motor. */
        var alLeer: () -> Unit = {}
        override suspend fun reservar(folio: AttemptId): Boolean = true.also { bitacora += "RESERVAR" }
        override fun soltar(folio: AttemptId): CierreDelLector = CierreDelLector.NO_SE_ABRIO
        override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura {
            lecturas++
            delay(1_000)
            alLeer()
            return ResultadoDeLectura.Leida(LecturasDePrueba.visaPlasticoVenta(importeCentavos).toque(lecturas), CierreDelLector.ACREDITADO)
        }
    }

    /** Blumon: cada token trae [vigencia] (`null` = sin `expires_in`); la venta y cada vuelta contestan lo que diga la prueba. */
    private class Blumon(private val bitacora: MutableList<String>) : PuertoBlumon {
        var vigencia: Long? = 10 * 60_000L
        var renovaciones = 0
        var renovar: () -> TokenDeBlumon? = { TokenDeBlumon("token-$renovaciones", vigencia) }
        val tokensDeVenta = mutableListOf<String>()
        val tokensDeVuelta = mutableListOf<String>()
        var venta: suspend (n: Int) -> Respuesta = { delay(1_000); http(200, APROBADA) }
        var vuelta: suspend (n: Int) -> Respuesta = { delay(1_000); http(200, REVERSADA) }

        override suspend fun iniciarSesion(espera: Duration): SesionBlumon =
            SesionBlumon(TOKEN_INICIAL, ByteArray(16) { (it + 1).toByte() }, "FFFF9876543210E00000".hexABytes(), 10, vigencia)

        override suspend fun renovarToken(espera: Duration): TokenDeBlumon? {
            renovaciones++
            return renovar()
        }

        override suspend fun cobrar(sesion: SesionBlumon, cuerpo: CuerpoDeBlumon, espera: Duration, limites: LimitesDelEnvio): Respuesta {
            bitacora += "POST_VENTA"
            tokensDeVenta += sesion.token
            return conEco(venta(tokensDeVenta.size), referenciaDe(cuerpo))
        }

        override suspend fun reversar(congelado: CuerpoCongelado, espera: Duration, limites: LimitesDelEnvio, alLeer: (Respuesta) -> Unit): Respuesta {
            bitacora += "POST_VUELTA"
            tokensDeVuelta += congelado.token
            return conEco(vuelta(tokensDeVuelta.size), referenciaDe(congelado.cuerpo))
        }

        override suspend fun validarCancelacion(sesion: SesionBlumon, operationNumber: Long, espera: Duration, alLeer: (Respuesta) -> Unit): Respuesta =
            throw UnsupportedOperationException()
        override suspend fun cancelar(
            sesion: SesionBlumon, operationNumber: Long, cuerpo: CuerpoDeBlumon, espera: Duration, alLeer: (Respuesta) -> Unit,
        ): Respuesta = throw UnsupportedOperationException()
    }

    private class Servidor : ReversoDelServidor {
        override suspend fun reportarResultado(venueId: String, id: AttemptId, r: ResultadoDelReverso): AcuseDelResultado =
            AcuseDelResultado.Reintentar
    }

    private inner class Mundo(val prueba: TestScope, relojes: Relojes) {
        var salto = 0L
        val ahora: () -> Long = { prueba.testScheduler.currentTime + salto }
        val io = StandardTestDispatcher(prueba.testScheduler)
        val trabajo = Job(prueba.coroutineContext[Job])
        val fondo = CoroutineScope(prueba.coroutineContext + trabajo)
        val bitacora = mutableListOf<String>()
        val db = LibretaDatabase.constructor(context, File(carpeta.root, "${UUID.randomUUID()}.db")).allowMainThreadQueries().build()
            .also { abiertas += it }
        val libreta = Libreta(db, ahora, { pared }, Libreta.PROCESO_ID) {}
        val lector = Lector(bitacora)
        val blumon = Blumon(bitacora)
        val motor = MotorDeCobro(
            identidad, lector, object : Red { override fun hayRed() = true }, blumon, libreta,
            ColaDeResultados(libreta, Servidor(), io), HuellaHmac(SecretKeySpec(ByteArray(32) { 3 }, "HmacSHA256")),
            CatalogoDeRechazos.BLUMON, relojes, fondo, ahora, { pared }, io,
        ).also { m -> m.bitacora = { bitacora += it } }

        fun solicitud(tocadoEn: Long = ahora()) = SolicitudDeVenta(AttemptId.nuevo(), "venue-1", 10_000, Origen.VINCULADO_AL_POS, tocadoEn)

        suspend fun terminal(s: SolicitudDeVenta): EventoDeCobro = motor.cobrar(s, Toque(s.id, s.tocadoEn)).toList().last()

        fun fila(s: SolicitudDeVenta): IntentoEntity = requireNotNull(libreta.buscar(s.id))
    }

    private fun prueba(relojes: Relojes = Relojes(), bloque: suspend Mundo.() -> Unit) = runTest {
        val m = Mundo(this, relojes)
        m.motor.recuperar()
        try {
            m.bloque()
            advanceUntilIdle()
        } finally {
            m.trabajo.complete()
        }
    }

    // ───────────── Paso 2: la sesión con la terminal quieta ─────────────

    @Test fun `token que vence antes de ahora+120 s se renueva con la terminal quieta`() = prueba {
        assertEquals(APROBADO, terminal(solicitud()).javaClass)
        salto += 8 * 60_000 + 30_000 // le quedan 90 s
        bitacora.clear()
        assertEquals(APROBADO, terminal(solicitud()).javaClass)
        assertEquals(1, blumon.renovaciones)
        assertEquals(listOf("SESION", "RESERVAR"), bitacora.take(2)) // se renueva ANTES de reservar el lector
        assertEquals("token-1", blumon.tokensDeVenta.last())
    }

    @Test fun `renovacion que devuelve un token de tokensMalos da NO_SALIO SIN_LLAVES y NO_SE_ABRIO`() = prueba {
        blumon.venta = { n -> delay(1_000); if (n == 1) http(401, "{}") else http(200, APROBADA) }
        terminal(solicitud()) // el inicial queda en tokensMalos
        blumon.renovar = { TokenDeBlumon(TOKEN_INICIAL, blumon.vigencia) } // Blumon devuelve el mismo token rechazado
        val lecturas = lector.lecturas
        val s = solicitud()
        bitacora.clear()
        assertEquals(NoSalioAlBanco(MotivoNoSalio.SIN_LLAVES, null), terminal(s))
        assertEquals(lecturas, lector.lecturas)
        assertEquals(CierreDelLector.NO_SE_ABRIO, fila(s).lectorCierre)
        assertFalse("ni reservó el lector: $bitacora", "RESERVAR" in bitacora) // revisión final D3 (Task 14 m2)
        assertEquals(1, blumon.tokensDeVenta.size)
    }

    @Test fun `renovacion que devuelve un token con menos de 120 s da NO_SALIO SIN_LLAVES y cero POST de venta`() = prueba {
        assertEquals(APROBADO, terminal(solicitud()).javaClass)
        salto += 9 * 60_000
        blumon.renovar = { TokenDeBlumon("token-corto", 100_000L) }
        val s = solicitud()
        bitacora.clear()
        assertEquals(NoSalioAlBanco(MotivoNoSalio.SIN_LLAVES, null), terminal(s))
        assertEquals(CierreDelLector.NO_SE_ABRIO, fila(s).lectorCierre)
        assertFalse("ni reservó el lector: $bitacora", "RESERVAR" in bitacora) // revisión final D3 (Task 14 m3)
        assertEquals(1, lector.lecturas)
        assertEquals(1, blumon.tokensDeVenta.size) // sólo la primera venta salió
    }

    @Test fun `sin expires_in el token vale 23 h`() = prueba {
        blumon.vigencia = null
        assertEquals(APROBADO, terminal(solicitud()).javaClass)
        salto += 22 * 3_600_000L
        assertEquals(APROBADO, terminal(solicitud()).javaClass)
        assertEquals(0, blumon.renovaciones) // a las 22 h todavía sirve
        salto += 3_600_000L - 60_000 // le queda 1 min de sus 23 h
        assertEquals(APROBADO, terminal(solicitud()).javaClass)
        assertEquals(1, blumon.renovaciones)
        assertEquals(listOf(TOKEN_INICIAL, TOKEN_INICIAL, "token-1"), blumon.tokensDeVenta)
    }

    // ───────────── Paso 7: la última preparación, antes del CAS ─────────────

    /** El reloj salta 9.5 min mientras se lee (al token le quedan 30 s): se renueva antes del CAS y nunca después. */
    @Test fun `en el paso 7 el token vale menos de ahora+60 s y se renueva ANTES del CAS`() = prueba(Relojes(plazoToque = 3_600_000)) {
        lector.alLeer = { salto += 9 * 60_000 + 30_000 }
        blumon.venta = { delay(1_000); Respuesta.SinRespuesta("TIEMPO", false) } // y además va al reverso: tampoco ahí se renueva
        blumon.vuelta = { delay(1_000); http(401, "{}") }
        val s = solicitud()
        terminal(s)
        prueba.advanceUntilIdle()
        assertEquals(1, blumon.renovaciones)
        assertEquals(listOf("token-1"), blumon.tokensDeVenta)
        val cas = bitacora.indexOf("CAS_PASO")
        assertTrue("$bitacora", cas > 0 && bitacora.indexOf("MARCAR_ENVIADO") > cas)
        assertEquals("$bitacora", 2, bitacora.take(cas).count { it == "SESION" }) // el inicio y la renovación del paso 7
        assertFalse("$bitacora", "SESION" in bitacora.drop(cas)) // ningún SESION después del CAS (ni antes de marcarEnviado)
    }

    @Test fun `60 s desde tocadoEn antes del CAS da NO_SALIO PLAZO y cero POST`() = prueba {
        val s = solicitud(tocadoEn = ahora() - 59_500) // el toque fue hace 59.5 s; la lectura tarda 1 s
        assertEquals(NoSalioAlBanco(MotivoNoSalio.PLAZO, null), terminal(s))
        assertEquals(EstadoDelIntento.NO_SALIO, fila(s).estado)
        assertEquals(MotivoNoSalio.PLAZO, fila(s).motivoNoSalio)
        assertTrue(blumon.tokensDeVenta.isEmpty())
        assertFalse("CAS_PASO" in bitacora)
    }

    // ───────────── Pasos 10 y 11: el 401/403 de la venta ─────────────

    @Test fun `401 de la venta deja NO_SE y NINGUNO sin compromiso ni vueltas`() = rechazoDeLaVenta(401)

    @Test fun `403 de la venta deja NO_SE y NINGUNO sin compromiso ni vueltas`() = rechazoDeLaVenta(403)

    private fun rechazoDeLaVenta(codigo: Int) = prueba {
        blumon.venta = { n -> delay(1_000); if (n == 1) http(codigo, "{}") else http(200, APROBADA) }
        val s = solicitud()
        assertEquals(PorConfirmar(s.importeCentavos), terminal(s))
        prueba.advanceUntilIdle()
        val f = fila(s)
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
        assertFalse(f.reversoSalio)
        assertTrue(blumon.tokensDeVuelta.isEmpty())
        assertEquals(0, blumon.renovaciones) // después del CAS no se renueva
        assertTrue(motor.tokenRechazado(TOKEN_INICIAL)) // el token quedó en tokensMalos
        // La siguiente venta renueva el token (con la terminal quieta) y cobra con el nuevo.
        assertEquals(APROBADO, terminal(solicitud()).javaClass)
        assertEquals(listOf(TOKEN_INICIAL, "token-1"), blumon.tokensDeVenta)
    }

    // ───────────── Paso 12: el 401/403 de una vuelta (L3) ─────────────

    @Test fun `401 en una vuelta no deja salir mas vueltas`() = rechazoDeUnaVuelta(401)

    @Test fun `403 en una vuelta no deja salir mas vueltas`() = rechazoDeUnaVuelta(403)

    private fun rechazoDeUnaVuelta(codigo: Int) = prueba {
        blumon.venta = { delay(15_000); Respuesta.SinRespuesta("TIEMPO", false) }
        blumon.vuelta = { n -> delay(1_000); if (n == 1) http(codigo, "{}") else http(200, REVERSADA) }
        val s = solicitud()
        assertEquals(PorConfirmar(s.importeCentavos), terminal(s))
        prueba.advanceUntilIdle()
        assertEquals(listOf(TOKEN_INICIAL), blumon.tokensDeVuelta) // una sola vuelta
        assertEquals(0, blumon.renovaciones)
        assertEquals(EstadoDelIntento.NO_SE, fila(s).estado)
        assertTrue(motor.tokenRechazado(TOKEN_INICIAL))
    }

    private companion object {
        const val TOKEN_INICIAL = "token-inicial"
        const val ECO = "@REF@"
        const val APROBADA = """{"status":true,"id":12345,"dataResponse":{"authorization":"ABC123","batch":"$ECO","simulation":false}}"""
        const val REVERSADA = """{"status":true,"id":12347,"dataResponse":{"description":"REVERSADA","batch":"$ECO","simulation":false}}"""
        val APROBADO = EventoDeCobro.Aprobado::class.java

        fun http(codigo: Int, cuerpo: String) = Respuesta.Http(codigo, cuerpo, true)

        fun referenciaDe(cuerpo: CuerpoDeBlumon): String {
            val bytes = Buffer().also { cuerpo.comoRequestBody().writeTo(it) }.readByteArray()
            return JsonParser.parseString(String(bytes)).asJsonObject.get("reference").asString
        }

        /** El eco que exige un éxito: `@REF@` por la `reference` que salió (como `MotorDeCobroVentaTest`). */
        fun conEco(r: Respuesta, ref: String): Respuesta {
            if (r !is Respuesta.Http) return r
            val cuerpo = Respuesta.Http::class.java.getDeclaredField("cuerpo").apply { isAccessible = true }.get(r) as String
            return if (ECO in cuerpo) Respuesta.Http(r.codigo, cuerpo.replace(ECO, ref), r.cuerpoVaciado) else r
        }
    }
}
