package com.avoqado.cobropropio.libreta

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.blumon.ClaseDelReverso
import com.avoqado.cobropropio.cripto.hexABytes
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ANOTADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.APROBADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ENVIADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SALIO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE_COBRO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.RECHAZADO
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.time.Instant

/** La marca que deja el gancho de prueba en la MISMA base: si la transacción se revierte, la marca también. */
@Entity(tableName = "marcas_de_prueba")
data class MarcaDePrueba(@PrimaryKey(autoGenerate = true) val id: Long = 0, val attemptId: String, val estado: EstadoDelIntento)

/** El DAO de la base ajena: el de la libreta más la marca de prueba (un nombre propio, para que Room no repita `LibretaDao_Impl`). */
@Dao
interface DaoDePrueba : LibretaDao {
    @Insert fun marcar(m: MarcaDePrueba)

    @Query("SELECT * FROM marcas_de_prueba ORDER BY id")
    fun marcas(): List<MarcaDePrueba>
}

/** Una base que NO es la de la libreta: trae sus dos tablas y una propia, como la base de la app. */
@Database(entities = [IntentoEntity::class, ContadorEntity::class, MarcaDePrueba::class], version = 1, exportSchema = false)
abstract class BaseAjenaDePrueba : RoomDatabase() {
    abstract fun dao(): DaoDePrueba
}

/**
 * Task 3 (hito 1 v4): la libreta sobre una base ajena avisa, DENTRO de la transacción que escribió la fila, cada final de una
 * venta y el compromiso de reversarla. Lo que lance el gancho revierte la escritura entera.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
// Sin Conscrypt, como LibretaTest: Robolectric lo registra como proveedor GLOBAL de la JVM.
@ConscryptMode(ConscryptMode.Mode.OFF)
class LibretaAlTerminarTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val base = Room.inMemoryDatabaseBuilder(context, BaseAjenaDePrueba::class.java).allowMainThreadQueries().build()
    private val dao = base.dao()
    private val reloj = 1_000L
    private val pared = Instant.parse("2026-12-01T18:00:00Z")

    /** Cada llamada al gancho, en orden. */
    private val llamadas = mutableListOf<Pair<IntentoEntity?, IntentoEntity>>()

    /** Lo que el gancho hace además de anotar y marcar; cada prueba lo cambia. */
    private var ademas: (IntentoEntity?, IntentoEntity) -> Unit = { _, _ -> }

    private val gancho = AlTerminarUnaVenta { previa, nueva ->
        llamadas += previa to nueva
        dao.marcar(MarcaDePrueba(attemptId = nueva.attemptId, estado = nueva.estado))
        ademas(previa, nueva)
    }

    @After fun cerrarLaBase() = base.close()

    private fun libreta(proceso: String = Libreta.PROCESO_ID, antesDelCommit: (String) -> Unit = {}) =
        Libreta(db = base, dao = dao, ahora = { reloj }, alTerminar = gancho, antesDelCommit = antesDelCommit, procesoId = proceso)

    private fun venta() = IntentoEntity(
        attemptId = AttemptId.nuevo().valor, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 12_300,
        vinculado = true, posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "fase3",
        origen = Origen.VINCULADO_AL_POS,
    )

    private fun cancelacionDe(original: IntentoEntity, venue: String = original.venueId) =
        venta().copy(operacion = Operacion.CANCELACION, operacionOriginal = original.attemptId, venueId = venue)

    private fun IntentoEntity.id() = AttemptId(attemptId)

    private fun conLectura(lectura: String) = DatosDelEnvio(null, null, null, null, null, null, null, null, lectura)

    /** Una venta `ENVIADO` con su propia lectura (su folio). */
    private fun enviada(l: Libreta, v: IntentoEntity = venta()): IntentoEntity {
        assertTrue(l.anotar(v))
        assertTrue(l.marcarEnviado(v.id(), reloj, conLectura(v.attemptId)))
        return v
    }

    /** Una venta con el reverso `RECLAMADO` (el compromiso ya llamó al gancho). */
    private fun reclamada(l: Libreta): IntentoEntity {
        val v = enviada(l)
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(v.id()))
        assertTrue(l.reclamarReverso(v.id()))
        return v
    }

    /** Las llamadas al gancho que deja [bloque], como (estado de la previa o null, estado de la nueva). */
    private fun llamadasDe(bloque: () -> Unit): List<Pair<EstadoDelIntento?, EstadoDelIntento>> {
        llamadas.clear()
        bloque()
        return llamadas.map { (previa, nueva) -> previa?.estado to nueva.estado }
    }

    private val ninguna = emptyList<Pair<EstadoDelIntento?, EstadoDelIntento>>()

    // a
    @Test fun `aprobacion vigente llama al gancho una vez dentro de la transaccion`() {
        val enElCommit = mutableListOf<List<String>>()
        val l = libreta(antesDelCommit = { op -> if (op == "guardarAprobacion") enElCommit += dao.marcas().map { it.attemptId } })
        val v = enviada(l)
        var dentro: EstadoDelIntento? = null
        ademas = { _, nueva -> dentro = dao.buscar(nueva.attemptId)!!.estado }
        assertEquals(listOf(ENVIADO to APROBADO), llamadasDe { assertEquals(Arbitraje.Vigente, l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3")) })
        assertEquals("dentro del gancho la fila ya dice APROBADO", APROBADO, dentro)
        assertEquals("antesDelCommit ve la marca del gancho", listOf(listOf(v.attemptId)), enElCommit)
        assertEquals(APROBADO, l.buscar(v.id())!!.estado)
        assertEquals(listOf(v.attemptId to APROBADO), dao.marcas().map { it.attemptId to it.estado })
    }

    // b
    @Test fun `gancho que lanza revierte el final`() {
        val l = libreta()
        val v = enviada(l)
        ademas = { _, _ -> throw IllegalStateException("gancho roto") }
        val e = runCatching { l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3") }.exceptionOrNull()
        assertTrue("$e", e is IllegalStateException && e.message == "gancho roto")
        assertEquals(ENVIADO, l.buscar(v.id())!!.estado)
        assertTrue("la marca del gancho se revirtió con la fila", dao.marcas().isEmpty())
    }

    // c
    @Test fun `tardia y ya resuelta no llaman al gancho`() {
        val l = libreta()
        val comprometida = enviada(l)
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(comprometida.id()))
        assertEquals(ninguna, llamadasDe {
            assertEquals(Arbitraje.Tardia, l.guardarAprobacion(comprometida.id(), 1_234_567, "A1B2C3"))
            assertEquals(Arbitraje.Tardia, l.guardarRechazo(comprometida.id(), "05", "DECLINADA"))
        })
        val aprobada = enviada(l)
        assertEquals(Arbitraje.Vigente, l.guardarAprobacion(aprobada.id(), 1_234_568, "A1B2C4"))
        assertEquals(ninguna, llamadasDe {
            assertTrue(l.guardarAprobacion(aprobada.id(), 1_234_568, "A1B2C4") is Arbitraje.YaResuelta)
            assertTrue(l.guardarRechazo(aprobada.id(), "05", "DECLINADA") is Arbitraje.YaResuelta)
        })
    }

    // d
    @Test fun `cada final de venta llama al gancho una vez con su estado`() {
        val l = libreta()
        // Primero, sin otras filas abiertas: recuperarAlArrancar con dos filas viejas de otro proceso ⇒ dos llamadas.
        val otro = libreta(proceso = "otro-proceso")
        val viejaAnotada = venta().also { assertTrue(otro.anotar(it)) }
        val viejaEnviada = enviada(otro)
        assertEquals(listOf(ANOTADO to NO_SALIO, ENVIADO to NO_SE), llamadasDe {
            assertEquals(listOf(viejaAnotada.id(), viejaEnviada.id()), l.recuperarAlArrancar { emptyList() })
        })

        val rechazada = enviada(l)
        assertEquals(listOf(ENVIADO to RECHAZADO), llamadasDe { assertEquals(Arbitraje.Vigente, l.guardarRechazo(rechazada.id(), "05", "DECLINADA")) })

        val sinRed = venta().also { assertTrue(l.anotar(it)) }
        assertEquals(listOf(ANOTADO to NO_SALIO), llamadasDe {
            l.transicionar(sinRed.id(), ANOTADO) { it.copy(estado = NO_SALIO, motivoNoSalio = MotivoNoSalio.SIN_RED) }
        })

        assertEquals("vetarPorCorte sin fila", listOf(null to NO_SALIO), llamadasDe { assertTrue(l.vetarPorCorte(venta())) })
        val anotada = venta().also { assertTrue(l.anotar(it)) }
        assertEquals("vetarPorCorte con fila ANOTADO", listOf(ANOTADO to NO_SALIO), llamadasDe { assertTrue(l.vetarPorCorte(anotada)) })

        val primera = enviada(l)
        val repetida = venta().also { assertTrue(l.anotar(it)) }
        assertEquals("lectura repetida", listOf(ANOTADO to NO_SALIO), llamadasDe {
            assertFalse(l.marcarEnviado(repetida.id(), reloj, conLectura(primera.attemptId)))
        })

        assertEquals(listOf(ENVIADO to NO_SE), llamadasDe { l.transicionar(primera.id(), ENVIADO) { it.copy(estado = NO_SE) } })

        val reversada = reclamada(l)
        assertEquals(listOf(ENVIADO to NO_SE_COBRO), llamadasDe {
            assertTrue(l.cerrarVuelta(reversada.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, NO_SE_COBRO, salio = true))
        })

        // cerrarSinVuelta ⇒ NO_SE; y el MISMO folio, después, NO_SE_COBRO: dos llamadas, una por final.
        val vencida = enviada(l)
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(vencida.id()))
        assertEquals(listOf(ENVIADO to NO_SE), llamadasDe { assertTrue(l.cerrarSinVuelta(vencida.id())) })
        assertEquals(listOf(NO_SE to NO_SE_COBRO), llamadasDe {
            assertTrue(l.reclamarReverso(vencida.id()))
            assertTrue(l.cerrarVuelta(vencida.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, NO_SE_COBRO, salio = true))
        })
    }

    // e (K7: el compromiso de reversar SÍ llama; lo prueba m)
    @Test fun `intermedios y cancelaciones no llaman al gancho`() {
        val l = libreta()
        val v = venta()
        assertEquals(ninguna, llamadasDe {
            assertTrue(l.anotar(v))
            assertTrue(l.marcarEnviado(v.id(), reloj, conLectura(v.attemptId)))
            assertEquals(356L, l.reservarContador("FFFF9876543210E00000".hexABytes(), 100))
        })
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(v.id()))
        assertEquals(ninguna, llamadasDe {
            assertTrue(l.reclamarReverso(v.id()))
            assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("68", false, pared), ResultadoParaReportar.PUDO_ENTRAR, null, salio = false))
            assertTrue(l.aplicarAcuse(v.id(), ResultadoParaReportar.PUDO_ENTRAR, EstadoDelReversoEnServidor.REVERSING, EstadoDelReporte.ENTREGADO) != null)
        })

        // Cada salida de anotarCancelacion, y una cancelación que llega a un final: ninguna es una venta.
        val original = enviada(l).also { assertEquals(Arbitraje.Vigente, l.guardarAprobacion(it.id(), 1_234_567, "A1B2C3")) }
        val ambito = original.ambito()
        val cancelacion = cancelacionDe(original)
        assertEquals(ninguna, llamadasDe {
            assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(cancelacion, ambito))
            assertEquals(ResultadoDeAnotarCancelacion.YaExiste, l.anotarCancelacion(cancelacionDe(original), ambito))
            assertEquals(ResultadoDeAnotarCancelacion.FolioUsado, l.anotarCancelacion(cancelacion, ambito))
            assertEquals(ResultadoDeAnotarCancelacion.OtroAmbito, l.anotarCancelacion(cancelacionDe(original, venue = "venue-2"), ambito))
            assertEquals(ResultadoDeAnotarCancelacion.SinVentaAprobada, l.anotarCancelacion(cancelacionDe(enviada(l)), ambito))
            l.transicionar(cancelacion.id(), ANOTADO) { it.copy(estado = NO_SALIO, motivoNoSalio = MotivoNoSalio.SIN_RED) }
        })
    }

    // f
    @Test fun `sobre no cierra la base ajena`() {
        val l = Libreta.sobre(base, dao, gancho)
        assertEquals("sobre usa el gancho que recibe", listOf(null to NO_SALIO), llamadasDe { assertTrue(l.vetarPorCorte(venta())) })
        val v = venta().also { assertTrue(l.anotar(it)) }
        l.cerrar()
        assertTrue("la base de la app sigue abierta", base.isOpen)
        assertEquals(ANOTADO, dao.buscar(v.attemptId)!!.estado)
    }

    // h (K7: 1 el compromiso + 0 la tardía + 1 NO_SE_COBRO)
    @Test fun `aprobacion tardia contra reverso`() {
        val l = libreta()
        val primero = enviada(l)
        assertEquals("el compromiso", listOf(ENVIADO to ENVIADO), llamadasDe {
            assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(primero.id()))
        })
        assertEquals("la tardía", ninguna, llamadasDe { assertEquals(Arbitraje.Tardia, l.guardarAprobacion(primero.id(), 1_234_567, "A1B2C3")) })
        assertEquals(listOf(ENVIADO to NO_SE_COBRO), llamadasDe {
            assertTrue(l.reclamarReverso(primero.id()))
            assertTrue(l.cerrarVuelta(primero.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, NO_SE_COBRO, salio = true))
        })

        // Al revés: la aprobación gana y el compromiso ya no aplica.
        val segundo = enviada(l)
        assertEquals(listOf(ENVIADO to APROBADO), llamadasDe {
            assertEquals(Arbitraje.Vigente, l.guardarAprobacion(segundo.id(), 1_234_568, "A1B2C4"))
            assertTrue(l.comprometerAReversar(segundo.id()) is Arbitraje.YaResuelta)
        })
    }

    // l
    @Test fun `recuperarSinMotor cierra ANOTADO ENVIADO y COMPROMETIDO de otro proceso`() {
        val otro = libreta(proceso = "otro-proceso")
        val anotada = venta().also { assertTrue(otro.anotar(it)) }
        val sinRespuesta = enviada(otro)
        val comprometida = enviada(otro).also { assertEquals(Arbitraje.Comprometido, otro.comprometerAReversar(it.id())) }
        val l = libreta()
        assertEquals("cada final llama al gancho", listOf(ANOTADO to NO_SALIO, ENVIADO to NO_SE, ENVIADO to NO_SE), llamadasDe {
            assertEquals(listOf(anotada.id(), sinRespuesta.id(), comprometida.id()), l.recuperarSinMotor())
        })
        // Los mismos finales que recuperarAlArrancar: NO_SALIO(INTERRUMPIDO), NO_SE, y el reverso NO_CONCLUYENTE sin reporte.
        assertEquals(MotivoNoSalio.INTERRUMPIDO, l.buscar(anotada.id())!!.motivoNoSalio)
        assertEquals(NO_SE, l.buscar(sinRespuesta.id())!!.estado)
        val c = l.buscar(comprometida.id())!!
        assertEquals(EstadoDelReverso.NO_CONCLUYENTE, c.reverso)
        assertEquals(EstadoDelReporte.NO_APLICA, c.reporte)
        assertEquals("nada más que cerrar", emptyList<AttemptId>(), l.recuperarSinMotor())
    }

    // l, revisión M2: con un motor armado, sus vivos no van en la lista y su venta ENVIADO saldría NO_SE. Truena sin escribir.
    @Test fun `recuperarSinMotor con un motor armado truena y no escribe nada`() {
        val otro = libreta(proceso = "otro-proceso")
        val deOtro = venta().also { assertTrue(otro.anotar(it)) }
        val l = libreta()
        l.tomarDueno()
        val viva = enviada(l)
        assertEquals(ninguna, llamadasDe { assertThrows(IllegalStateException::class.java) { l.recuperarSinMotor() } })
        assertEquals("la venta viva del motor sigue ENVIADO", ENVIADO, l.buscar(viva.id())!!.estado)
        assertEquals("la de otro proceso sigue ANOTADO", ANOTADO, l.buscar(deOtro.id())!!.estado)
        assertEquals("sin marcas del gancho", emptyList<MarcaDePrueba>(), dao.marcas())
    }

    // Task 6: el compromiso de hoy (con la vuelta 1 reclamada) avisa al gancho UNA vez, dentro de su transacción.
    @Test fun `comprometerYReclamar llama al gancho una vez y deja la vuelta 1 reclamada`() {
        val enElCommit = mutableListOf<List<String>>()
        val l = libreta(antesDelCommit = { op -> if (op == "comprometerYReclamar") enElCommit += dao.marcas().map { it.attemptId } })
        val v = enviada(l)
        llamadas.clear()
        assertEquals(Compromiso.RECLAMADO, l.comprometerYReclamar(v.id(), reloj, tokenRechazado = false))
        val (previa, nueva) = llamadas.single()
        assertEquals(EstadoDelReverso.PENDIENTE, previa!!.reverso)
        assertEquals(EstadoDelReverso.RECLAMADO, nueva.reverso)
        assertEquals(ENVIADO, nueva.estado)
        assertEquals("antesDelCommit ve la marca del gancho", listOf(listOf(v.attemptId)), enElCommit)
    }

    // m
    @Test fun `el compromiso llama al gancho una vez`() {
        val enElCommit = mutableListOf<List<String>>()
        val l = libreta(antesDelCommit = { op -> if (op == "comprometerAReversar") enElCommit += dao.marcas().map { it.attemptId } })
        val v = enviada(l)
        var dentro: EstadoDelReverso? = null
        ademas = { _, nueva -> dentro = dao.buscar(nueva.attemptId)!!.reverso }
        llamadas.clear()
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(v.id()))
        val (previa, nueva) = llamadas.single()
        assertEquals(EstadoDelReverso.PENDIENTE, previa!!.reverso) // Task 6: la venta salió con el pendiente
        assertEquals(EstadoDelReverso.COMPROMETIDO, nueva.reverso)
        assertEquals(ENVIADO, nueva.estado)
        assertEquals("dentro del gancho la fila ya está comprometida", EstadoDelReverso.COMPROMETIDO, dentro)
        assertEquals("antesDelCommit ve la marca del gancho", listOf(listOf(v.attemptId)), enElCommit)

        // Lo que sigue del reverso sin un final no llama; un final, sí.
        assertEquals(ninguna, llamadasDe {
            assertTrue(l.reclamarReverso(v.id()))
            assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("68", true, pared), null, null, salio = false))
            assertTrue(l.reclamarReverso(v.id()))
            assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, null, salio = false))
        })
        assertEquals(listOf(ENVIADO to NO_SE_COBRO), llamadasDe { l.transicionar(v.id(), ENVIADO) { it.copy(estado = NO_SE_COBRO, reversoSalio = true) } })
    }
}
