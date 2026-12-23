package com.avoqado.cobropropio.motor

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
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.EventoDeCobro.Aprobado
import com.avoqado.cobropropio.dominio.EventoDeCobro.Cortado
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.EventoDeCobro.TerminalOcupada
import com.avoqado.cobropropio.dominio.EvidenciaCapturada
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeCancelacion
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.EstadoDelReversoEnServidor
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.util.Collections
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration

/**
 * Task 5 (§4): un solo dueño del motor. Una venta a la vez; con el motor ocupado, `TerminalOcupada` en el acto y sin anotar
 * nada; el motor nace `RECUPERANDO` y ninguna venta entra antes de que Room cierre lo que quedó abierto. Reloj virtual, Blumon y
 * el SERVIDOR simulados, la libreta real sobre un archivo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class DuenoDelMotorTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val abiertas = mutableListOf<LibretaDatabase>()

    @After fun cerrar() {
        abiertas.forEach { if (it.isOpen) it.close() }
    }

    private fun mundo(prueba: TestScope, archivo: File = File(carpeta.root, "${UUID.randomUUID()}.db"), proceso: String = Libreta.PROCESO_ID) =
        MundoDelDueno(prueba, archivo, proceso).also { abiertas += it.db }

    /** El motor ya armado: `recuperar()` lo soltó (C3). */
    private fun prueba(bloque: suspend MundoDelDueno.() -> Unit) = runTest {
        val m = mundo(this)
        m.motor.recuperar()
        try {
            m.bloque()
        } finally {
            m.cerrar()
        }
    }

    @Test fun `mismo folio y contrato se adjunta`() = prueba {
        val s = solicitud()
        val primero = enVuelo(s)
        assertEquals(Ocupacion.COBRANDO, motor.ocupacion.value)
        // Otra pantalla, el mismo contrato con otro momento del toque (no cuenta en el contrato): se adjunta al mismo intento.
        val otra = s.copy(tocadoEn = s.tocadoEn + 7)
        val segundo = cobrar(otra, Toque(s.id, otra.tocadoEn))
        assertTrue(segundo.last() is Aprobado)
        assertEquals(primero.await().last(), segundo.last())
        assertEquals(1, blumon.ventas)
        assertEquals(1, filas())
    }

    /** Task 16 (rutas A7): el toque es del instante de ESTA solicitud; con otro, no entra, no anota y el toque sigue sin gastar. */
    @Test fun `un toque de otro instante no entra`() = prueba {
        val s = solicitud()
        val ajeno = Toque(s.id, s.tocadoEn - 1)
        val e = runCatching { cobrar(s, ajeno) }.exceptionOrNull()
        assertTrue("rechazado: $e", e is IllegalArgumentException)
        assertEquals(0, filas())
        assertEquals(0, blumon.ventas)
        assertEquals(Ocupacion.LIBRE, motor.ocupacion.value)
        assertTrue("el toque no se gastó", ajeno.entregar())
        assertTrue(cobrar(s).last() is Aprobado)
    }

    @Test fun `con otro contrato ContratoDistinto`() = prueba {
        val s = solicitud()
        val primero = enVuelo(s)
        assertEquals(listOf(EventoDeCobro.ContratoDistinto), cobrar(s.copy(importeCentavos = 5_000), Toque(s.id, ahora())))
        assertTrue(primero.await().last() is Aprobado)
        assertEquals(1, blumon.ventas)
        assertEquals(10_000L, libreta.buscar(s.id)?.importeCentavos)
    }

    @Test fun `otro folio con dueno vivo TerminalOcupada sin anotar nada`() = prueba {
        val vivo = solicitud()
        val primero = enVuelo(vivo)
        val ventas = blumon.ventas
        val otro = solicitud()
        val t = prueba.currentTime
        assertEquals(listOf(TerminalOcupada), cobrar(otro))
        assertEquals("en el acto", t, prueba.currentTime)
        assertNull(libreta.buscar(otro.id))
        assertEquals(1, filas())
        assertEquals(ventas, blumon.ventas)
        assertTrue(primero.await().last() is Aprobado)
        assertEquals(1, blumon.ventas)
        prueba.advanceUntilIdle()
        assertEquals(Ocupacion.LIBRE, motor.ocupacion.value)
    }

    @Test fun `folio terminado consultado con otro dueno contesta su final`() = prueba {
        val terminado = solicitud()
        val final = cobrar(terminado).last()
        assertTrue(final is Aprobado)
        prueba.runCurrent()
        assertFalse(motor.intentos.containsKey(terminado.id))
        val primero = enVuelo(solicitud())
        var busquedas = 0
        motor.antesDeBuscar = { if (it == terminado.id) busquedas++ }
        assertEquals(listOf(final), cobrar(terminado, Toque(terminado.id, ahora())))
        assertEquals("una búsqueda por llave", 1, busquedas)
        assertTrue(primero.await().last() is Aprobado)
        assertEquals(2, blumon.ventas)
    }

    @Test fun `Cancelar gana el toque antes de ENTREGADO Cortado y cero filas en intentos`() = prueba {
        val s = solicitud()
        val t = toque(s)
        assertTrue(t.vencer()) // el vigía de la app ganó
        assertEquals(listOf(Cortado), cobrar(s, t))
        assertEquals(0, filas())
        assertTrue(motor.intentos.isEmpty())
        assertEquals(0, lector.lecturas)
        assertEquals(0, blumon.ventas)
        assertEquals(Ocupacion.LIBRE, motor.ocupacion.value)
    }

    /**
     * Revisión final C3 (Codex 8): el toque vencido por reloj no entra aunque el vigía de la app no haya corrido (hilo principal
     * ocupado): `Cortado`, ninguna fila, nada leído ni enviado. El toque queda tomado por el motor, así que la app pinta el final
     * («No se pudo preparar el cobro.») y el vigía tardío ya no pinta encima.
     */
    @Test fun `un toque vencido por reloj no entra aunque el vigia no haya corrido`() = prueba {
        val s = solicitud()
        val t = toque(s)
        prueba.testScheduler.advanceTimeBy(Relojes().plazoToque)
        assertEquals(listOf(Cortado), cobrar(s, t))
        assertEquals(0, filas())
        assertEquals(0, lector.lecturas)
        assertEquals(0, blumon.ventas)
        assertFalse("el vigía tardío ya no lo vence", t.vencer())
        assertEquals(Ocupacion.LIBRE, motor.ocupacion.value)
    }

    /** C3: el plazo se vuelve a mirar pegado al CAS del punto sin retorno, ya con el lector suelto: `NO_SALIO(PLAZO)`, cero ventas. */
    @Test fun `el plazo del toque se mira otra vez junto al punto sin retorno`() = prueba {
        val s = solicitud()
        motor.antesDelPuntoSinRetorno = { delay(Relojes().plazoToque) }
        assertEquals(NoSalioAlBanco(MotivoNoSalio.PLAZO, null), cobrar(s).last())
        val f = requireNotNull(libreta.buscar(s.id))
        assertEquals(EstadoDelIntento.NO_SALIO, f.estado)
        assertEquals(MotivoNoSalio.PLAZO, f.motivoNoSalio)
        assertEquals(0, blumon.ventas)
    }

    @Test fun `Cancelar entre ENTREGADO y el alta deja el veto durable antes de CORTADO`() = prueba {
        val s = solicitud()
        val t = toque(s)
        var corte: ResultadoDelCorte? = null
        var vetoAlContestar: IntentoEntity? = null
        // El toque ya se entregó y el folio todavía no tiene su alta: la búsqueda de la admisión es el hueco.
        motor.antesDeBuscar = { id ->
            if (id == s.id && corte == null) {
                corte = motor.cortar(s)
                vetoAlContestar = libreta.buscar(s.id)
            }
        }
        val noSalio = NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null)
        assertEquals(listOf(noSalio), cobrar(s, t))
        assertFalse("ya estaba entregado", t.vencer())
        assertEquals(ResultadoDelCorte.CORTADO, corte)
        val veto = requireNotNull(vetoAlContestar)
        assertEquals(EstadoDelIntento.NO_SALIO, veto.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, veto.motivoNoSalio)
        assertTrue(veto.cortarAntesDeSalir)
        // Repetirlo da lo mismo.
        assertEquals(ResultadoDelCorte.CORTADO, motor.cortar(s))
        assertEquals(listOf(noSalio), cobrar(s, toque(s)))
        assertEquals(1, filas())
        assertEquals(0, lector.lecturas)
        assertEquals(0, blumon.ventas)
    }

    /** C3 e invariante 13: la entrega HTTP de los reportes no retiene el dueño; Room sí. */
    @Test fun `al armarse nace RECUPERANDO y ninguna venta entra antes de cerrar Room`() = runTest {
        val archivo = File(carpeta.root, "${UUID.randomUUID()}.db")
        // Otro proceso deja un reporte pendiente: la venta no contestó, se reversó y su acuse nunca llegó.
        val antes = mundo(this, archivo, proceso = "proceso-anterior")
        antes.motor.recuperar()
        antes.blumon.venta = { delay(15_000); Respuesta.SinRespuesta("TIEMPO", false) }
        antes.servidor.acuse = { awaitCancellation() }
        val previa = antes.solicitud()
        assertEquals(EventoDeCobro.NoSeCobro, antes.cobrar(previa).last())
        antes.trabajo.cancel()
        advanceUntilIdle()
        assertEquals(EstadoDelReporte.PENDIENTE, antes.libreta.buscar(previa.id)?.reporte)
        antes.db.close()

        val m = mundo(this, archivo)
        m.lector.lecturas = antes.lector.lecturas // otra tarjeta: la misma lectura en el mismo archivo es LECTURA_REPETIDA
        val colgado = CompletableDeferred<AcuseDelResultado>()
        m.servidor.acuse = { colgado.await() }
        assertEquals(Ocupacion.PREPARANDO_TERMINAL, m.motor.ocupacion.value)
        val temprana = m.solicitud()
        assertEquals(listOf(TerminalOcupada), m.cobrar(temprana))
        var dentroDeRoom: List<EventoDeCobro>? = null
        val enRoom = m.solicitud()
        m.motor.antesDeRecuperar = { dentroDeRoom = m.cobrar(enRoom) }
        val recuperacion = async { m.motor.recuperar() }
        runCurrent()
        assertEquals(listOf(TerminalOcupada), dentroDeRoom)
        assertEquals("la entrega sigue colgada", listOf(previa.id), m.servidor.reportados)
        assertFalse(recuperacion.isCompleted)
        assertEquals(Ocupacion.LIBRE, m.motor.ocupacion.value)
        assertTrue(m.cobrar(m.solicitud()).last() is Aprobado)
        assertNull(m.libreta.buscar(temprana.id))
        assertNull(m.libreta.buscar(enRoom.id))
        colgado.complete(AcuseDelResultado.Guardado(EstadoDelReversoEnServidor.REVERSED, "evt-1", null))
        assertTrue(previa.id in recuperacion.await())
        assertEquals(EstadoDelReporte.ENTREGADO, m.libreta.buscar(previa.id)?.reporte)
        m.cerrar()
    }

    /**
     * Revisión final I2 (mata M7): la venta se intenta DENTRO de la transacción de `recuperarAlArrancar`, antes de su commit. La
     * parte síncrona de `cobrar` (la puerta del dueño) corre ahí mismo (`UNDISPATCHED`); con el dueño todavía `RECUPERANDO` contesta
     * `TerminalOcupada`, sin fila ni POST. Si el dueño se soltara antes de cerrar Room, esa venta tomaría el motor y saldría.
     */
    @Test fun `ninguna venta entra mientras la transaccion de recuperar sigue abierta`() = runTest {
        val m = mundo(this)
        val s = m.solicitud()
        var enLaTransaccion: Ocupacion? = null
        var venta: Deferred<List<EventoDeCobro>>? = null
        m.alCommit = { op ->
            if (op == "recuperarAlArrancar" && venta == null) {
                enLaTransaccion = m.motor.ocupacion.value
                venta = async(start = CoroutineStart.UNDISPATCHED) { m.cobrar(s) }
            }
        }
        m.motor.recuperar()
        assertEquals(Ocupacion.PREPARANDO_TERMINAL, enLaTransaccion)
        assertEquals(listOf(TerminalOcupada), requireNotNull(venta).await())
        advanceUntilIdle()
        assertEquals(0, m.blumon.ventas)
        assertNull(m.libreta.buscar(s.id))
        assertEquals(0, m.filas())
        m.cerrar()
    }

    /**
     * Revisión final I3 (mata «marcarEnviado antes del CAS»): el corte gana el CAS en memoria justo antes del punto sin retorno y
     * su veto durable se queda esperando. Nada va entre el CAS y la escritura: la fila nunca llega a `ENVIADO`, no hay
     * `MARCAR_ENVIADO` ni POST, y al soltarse el veto el corte contesta `CORTADO`.
     */
    @Test fun `un corte que gana el CAS antes del punto sin retorno nunca deja la fila ENVIADO`() = prueba {
        val s = solicitud()
        val bitacora = mutableListOf<String>()
        motor.bitacora = { bitacora += it }
        val enElVeto = CompletableDeferred<Unit>()
        val soltarElVeto = CompletableDeferred<Unit>()
        var corte: Deferred<ResultadoDelCorte>? = null
        motor.antesDeVetar = { id -> if (id == s.id) { enElVeto.complete(Unit); soltarElVeto.await() } }
        motor.antesDelPuntoSinRetorno = {
            // El corte cancela el trabajo: una espera cancelable saldría por el camino viejo.
            withContext(NonCancellable) {
                corte = prueba.async { motor.cortar(s) }
                enElVeto.await()
            }
        }
        cobrar(s)
        prueba.advanceUntilIdle()
        val f = requireNotNull(libreta.buscar(s.id))
        assertEquals(EstadoDelIntento.NO_SALIO, f.estado)
        assertTrue(f.cortarAntesDeSalir)
        assertFalse("MARCAR_ENVIADO" in bitacora)
        assertFalse("CAS_PASO" in bitacora)
        assertEquals(0, blumon.ventas)
        soltarElVeto.complete(Unit)
        assertEquals(ResultadoDelCorte.CORTADO, requireNotNull(corte).await())
        assertEquals(EstadoDelIntento.NO_SALIO, libreta.buscar(s.id)?.estado)
        assertEquals(0, blumon.ventas)
    }

    @Test fun `calentar con el dueno ocupado no hace nada`() = runTest {
        val m = mundo(this) // sin recuperar: el dueño es RECUPERANDO
        m.motor.calentar()
        assertEquals(0, m.blumon.inits)
        assertEquals(Ocupacion.PREPARANDO_TERMINAL, m.motor.ocupacion.value)
        m.motor.recuperar()
        m.motor.calentar() // libre y sin sesión: ahora sí va a la red
        assertEquals(1, m.blumon.inits)
        assertEquals(Ocupacion.LIBRE, m.motor.ocupacion.value)
        m.cerrar()
    }

    @Test fun `calentar sin necesidad de red no toma el dueno`() = prueba {
        assertTrue(cobrar(solicitud()).last() is Aprobado) // la venta deja la sesión vigente
        prueba.runCurrent()
        val vistos = mutableListOf<Ocupacion>()
        val oyente = prueba.backgroundScope.launch(UnconfinedTestDispatcher(prueba.testScheduler)) { motor.ocupacion.collect { vistos += it } }
        motor.calentar()
        oyente.cancel()
        assertEquals(listOf(Ocupacion.LIBRE), vistos)
        assertEquals(1, blumon.inits)
    }

    @Test fun `T9 con el motor ocupado contesta en el acto y no ejecuta`() = prueba {
        val original = solicitud()
        assertTrue(cobrar(original).last() is Aprobado)
        val primero = enVuelo(solicitud())
        val c = SolicitudDeCancelacion(AttemptId.nuevo(), VENUE, original.id)
        val t = prueba.currentTime
        assertEquals(listOf(TerminalOcupada), motor.cancelar(c).toList())
        assertEquals("en el acto", t, prueba.currentTime)
        assertNull(libreta.buscar(c.id))
        assertEquals(0, blumon.cancelaciones)
        assertTrue(primero.await().last() is Aprobado)
    }

    @Test fun `anotar guarda turno, cajon, contexto y hora de pared de la solicitud`() = prueba {
        val caja = CajaDelFolio("MANAGED", "turno-local-1", "cajon-1", "turno-servidor-1", CONTEXTO)
        val conCaja = solicitud(caja)
        assertTrue(cobrar(conCaja).last() is Aprobado)
        val f = requireNotNull(libreta.buscar(conCaja.id))
        assertEquals(caja, CajaDelFolio(f.shiftMembership!!, f.localShiftSessionId, f.cashDrawerSessionId, f.serverShiftId, f.contextoJson!!))
        assertEquals(pared.toEpochMilli(), f.creadoEnParedMs)

        val sinCaja = solicitud() // el laboratorio
        assertTrue(cobrar(sinCaja).last() is Aprobado)
        val g = requireNotNull(libreta.buscar(sinCaja.id))
        assertEquals(
            listOf<Any?>(null, null, null, null, null, null),
            listOf(g.shiftMembership, g.localShiftSessionId, g.cashDrawerSessionId, g.serverShiftId, g.contextoJson, g.creadoEnParedMs),
        )
    }

    internal companion object {
        const val VENUE = "venue-1"
        const val CONTEXTO = """{"registro":"contexto de prueba"}"""
    }
}

// ───────────── El mundo de las pruebas del dueño (también lo usa `AlAnotarTest`) ─────────────

/**
 * El lector: 1 s por lectura, o [demora]. DP5 (Task 13): `leer` cierra con [cierreDeLeer] (por número de lectura) y `soltar` de
 * cada folio contesta [alSoltar]; [lectura] cambia lo que `leer` hace después de su demora (colgarse, lanzar).
 * Bloque 2: [chip] = el chip ganó el sondeo de ese folio; [dejados], lo que el motor le contestó a cada folio, en orden, y
 * [horasDeDejar], a qué hora ([ahora]) dejó cada una.
 */
internal class LectorDelDueno(private val ahora: () -> Long) : LectorDeTarjeta {
    var lecturas = 0
    var demora = 1_000L
    var cierreDeLeer: (Int) -> CierreDelLector = { CierreDelLector.ACREDITADO }
    var alSoltar: (AttemptId) -> CierreDelLector = { CierreDelLector.NO_SE_ABRIO }
    var alReservar: suspend (AttemptId) -> Boolean = { true }
    var lectura: suspend (Long) -> ResultadoDeLectura =
        { ResultadoDeLectura.Leida(LecturasDePrueba.visaPlasticoVenta(it).toque(lecturas), cierreDeLeer(lecturas)) }
    val reservados = mutableListOf<AttemptId>()
    val soltados = mutableListOf<AttemptId>()
    val dejados: MutableList<Pair<AttemptId, RespuestaDelBanco>> = Collections.synchronizedList(mutableListOf())
    val horasDeDejar: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    val detenidos = mutableListOf<AttemptId>()
    val reservasConChip = mutableListOf<Boolean>()
    val reservasSoloChip = mutableListOf<Boolean>()
    val evidencias = mutableMapOf<AttemptId, EvidenciaCapturada>()
    var chip: (AttemptId) -> Boolean = { false }
    var estaColgado = false

    /** Lo pone el mundo: anota cada `dejar` en su `orden`. */
    var alDejar: () -> Unit = {}

    /** Los folios de cada `evidenciaGuardada`, en orden; y lo que corre en ese momento, y al pedir una evidencia. */
    val guardadas = mutableListOf<AttemptId>()
    var alGuardarEvidencia: (AttemptId) -> Unit = {}
    var alPedirEvidencia: () -> Unit = {}

    override suspend fun reservar(folio: AttemptId, operacion: Operacion, importeCentavos: Long, chip: Boolean, soloChip: Boolean): Boolean {
        reservasConChip += chip
        reservasSoloChip += soloChip
        return reservar(folio)
    }

    override fun detener(folio: AttemptId) {
        detenidos += folio
    }

    override fun dejar(folio: AttemptId, respuesta: RespuestaDelBanco) {
        dejados += folio to respuesta
        horasDeDejar += ahora()
        alDejar()
    }

    override fun sesionDeChip(folio: AttemptId): Boolean = chip(folio)

    override fun colgado(): Boolean = estaColgado

    override suspend fun evidencia(folio: AttemptId, esperaMs: Long): EvidenciaCapturada? {
        alPedirEvidencia()
        if (folio !in evidencias) delay(esperaMs) // como el de verdad: sin evidencia, la espera se gasta entera
        return evidencias[folio]
    }

    override fun evidenciasSinTomar(): List<EvidenciaCapturada> = evidencias.values.toList()

    override fun evidenciaGuardada(folio: AttemptId) {
        evidencias.remove(folio)
        guardadas += folio
        alGuardarEvidencia(folio)
    }

    override suspend fun reservar(folio: AttemptId): Boolean {
        reservados += folio
        return alReservar(folio)
    }

    override fun soltar(folio: AttemptId): CierreDelLector {
        soltados += folio
        return alSoltar(folio)
    }

    override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura {
        lecturas++
        delay(demora)
        return lectura(importeCentavos)
    }
}

/** Blumon: aprueba en 1 s con el eco de la `reference` que salió; la cancelación no debe llegar aquí. */
internal class BlumonDelDueno : PuertoBlumon {
    var inits = 0
    var ventas = 0
    var cancelaciones = 0
    /** Lo que salió en cada venta, y cuántos reversos salieron. */
    val cuerpos = mutableListOf<String>()
    var reversos = 0
    /** Lo que saldría en cada reverso: el de la venta con su motivo, como lo manda `ClienteBlumon`. */
    val cuerposDeReverso = mutableListOf<String>()
    /** Task 13: Blumon no da sesión (el paso 2 sale `SIN_LLAVES`). */
    var sinSesion = false
    /** Blumon tampoco renueva el token. */
    var sinToken = false
    var venta: suspend (referencia: String) -> Respuesta = { delay(1_000); Respuesta.Http(200, APROBADA.replace(ECO, it), true) }
    /** Lo que contesta cada vuelta del reverso: sin tocarla, `REVERSADA` en 1 s. */
    var reverso: suspend (referencia: String) -> Respuesta = { delay(1_000); Respuesta.Http(200, REVERSADA.replace(ECO, it), true) }

    override suspend fun iniciarSesion(espera: Duration): SesionBlumon? {
        inits++
        if (sinSesion) return null
        return SesionBlumon("token-del-dueno", ByteArray(16) { (it + 1).toByte() }, "FFFF9876543210E00000".hexABytes(), 10)
    }

    override suspend fun renovarToken(espera: Duration) = if (sinToken) null else TokenDeBlumon("token-renovado")

    override suspend fun cobrar(sesion: SesionBlumon, cuerpo: CuerpoDeBlumon, espera: Duration, limites: LimitesDelEnvio): Respuesta {
        ventas++
        cuerpos += texto(cuerpo)
        return venta(referenciaDe(cuerpo))
    }

    override suspend fun reversar(congelado: CuerpoCongelado, espera: Duration, limites: LimitesDelEnvio, alLeer: (Respuesta) -> Unit): Respuesta {
        reversos++
        cuerposDeReverso += texto(congelado.cuerpo.conMotivoDeReverso())
        return reverso(referenciaDe(congelado.cuerpo))
    }

    override suspend fun validarCancelacion(sesion: SesionBlumon, operationNumber: Long, espera: Duration, alLeer: (Respuesta) -> Unit): Respuesta {
        cancelaciones++
        throw UnsupportedOperationException("no debe ejecutarse")
    }

    override suspend fun cancelar(
        sesion: SesionBlumon, operationNumber: Long, cuerpo: CuerpoDeBlumon, espera: Duration, alLeer: (Respuesta) -> Unit,
    ): Respuesta {
        cancelaciones++
        throw UnsupportedOperationException("no debe ejecutarse")
    }

    private fun texto(cuerpo: CuerpoDeBlumon): String = Buffer().also { cuerpo.comoRequestBody().writeTo(it) }.readUtf8()

    private fun referenciaDe(cuerpo: CuerpoDeBlumon): String = JsonParser.parseString(texto(cuerpo)).asJsonObject.get("reference").asString

    companion object {
        const val ECO = "@REF@"
        const val APROBADA = """{"status":true,"id":12345,"dataResponse":{"authorization":"ABC123","batch":"$ECO","simulation":false}}"""
        const val REVERSADA = """{"status":true,"id":12347,"dataResponse":{"description":"REVERSADA","batch":"$ECO","simulation":false}}"""
    }
}

internal class ServidorDelDueno : ReversoDelServidor {
    val reportados = mutableListOf<AttemptId>()
    var acuse: suspend () -> AcuseDelResultado = { AcuseDelResultado.Guardado(EstadoDelReversoEnServidor.REVERSED, "evt-1", null) }

    override suspend fun reportarResultado(venueId: String, id: AttemptId, r: ResultadoDelReverso): AcuseDelResultado {
        reportados += id
        return acuse()
    }
}

/** Un motor sobre su libreta, en el reloj virtual de [prueba]. Nace `RECUPERANDO`: quien lo usa llama a `recuperar()`. */
internal class MundoDelDueno(
    val prueba: TestScope,
    archivo: File,
    proceso: String = Libreta.PROCESO_ID,
    chipAbierto: Boolean = false,
    alAnotar: (IntentoEntity) -> Boolean = { true },
) {
    val pared: Instant = Instant.parse("2026-12-04T18:00:00Z")
    val ahora: () -> Long = { prueba.testScheduler.currentTime }
    private val io = StandardTestDispatcher(prueba.testScheduler)
    val trabajo = Job(prueba.coroutineContext[Job])
    private val fondo = CoroutineScope(prueba.coroutineContext + trabajo)
    val db: LibretaDatabase = LibretaDatabase.constructor(ApplicationProvider.getApplicationContext(), archivo).allowMainThreadQueries().build()
    /** Corre DENTRO de cada transacción de escritura de la libreta, antes del commit (revisión final I2). */
    var alCommit: (String) -> Unit = {}
    val libreta = Libreta(
        db = db, dao = db.dao(), ahora = ahora, antesDelCommit = { alCommit(it) }, procesoId = proceso, relojDePared = { pared },
        alAnotar = alAnotar,
    )
    var formaDelSobre: (AttemptId, String) -> Unit = { _, _ -> }
    /** Lo que el motor hizo con la tarjeta y con Room, en orden: `dejar`, `room+` (por `sinCobro`) y `room-`. */
    val orden: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val lector = LectorDelDueno(ahora).also { it.alDejar = { orden += "dejar" } }
    var hayRed = true
    val blumon = BlumonDelDueno()
    val servidor = ServidorDelDueno()
    val motor = MotorDeCobro(
        IDENTIDAD, lector, object : Red { override fun hayRed() = hayRed }, blumon, libreta, ColaDeResultados(libreta, servidor, io), HUELLA,
        CatalogoDeRechazos.BLUMON, Relojes(), fondo, ahora, { pared }, io, chipAbierto, { id, forma -> formaDelSobre(id, forma) },
    ).also { it.antesDeRoom = { porSinCobro -> orden += if (porSinCobro) "room+" else "room-" } }

    fun solicitud(caja: CajaDelFolio? = null) =
        SolicitudDeVenta(AttemptId.nuevo(), DuenoDelMotorTest.VENUE, 10_000, Origen.VINCULADO_AL_POS, ahora(), caja)

    fun toque(s: SolicitudDeVenta) = Toque(s.id, s.tocadoEn)

    suspend fun cobrar(s: SolicitudDeVenta, t: Toque = toque(s)): List<EventoDeCobro> = motor.cobrar(s, t).toList()

    /** Una venta que se queda leyendo la tarjeta 5 s: el motor queda `COBRANDO`. */
    fun enVuelo(s: SolicitudDeVenta): Deferred<List<EventoDeCobro>> {
        lector.demora = 5_000
        return prueba.async { cobrar(s) }.also { prueba.testScheduler.runCurrent() }
    }

    fun filas(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM intentos").use { it.moveToFirst(); it.getInt(0) }

    fun cerrar() {
        trabajo.complete()
    }

    private companion object {
        val IDENTIDAD = Identidad("AVOQADO", "388", "1234567890", "9000000001", "A910S", "fase2", Ambiente.SANDBOX)
        val HUELLA = HuellaHmac(SecretKeySpec(ByteArray(32) { 3 }, "HmacSHA256"))
    }
}
