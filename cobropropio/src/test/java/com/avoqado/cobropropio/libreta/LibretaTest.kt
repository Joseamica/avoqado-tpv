package com.avoqado.cobropropio.libreta

import android.content.Context
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.blumon.ClaseDelReverso
import com.avoqado.cobropropio.cripto.Dukpt
import com.avoqado.cobropropio.cripto.hexABytes
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.EvidenciaDelChip
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.RegresoDelChip
import com.avoqado.cobropropio.dominio.TipoDeCriptograma
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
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
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
// Sin Conscrypt: Robolectric lo registra como proveedor GLOBAL de la JVM y cambia el TLS de EnvioUnicoTest, que corre después.
@ConscryptMode(ConscryptMode.Mode.OFF)
class LibretaTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var reloj = 1_000L
    private var pared = Instant.parse("2026-11-18T18:00:00Z")
    private lateinit var archivo: File
    private val abiertas = mutableListOf<LibretaDatabase>()

    @Before fun preparar() {
        archivo = File(carpeta.root, "libreta.db")
    }

    @After fun cerrarTodo() {
        abiertas.forEach { if (it.isOpen) it.close() }
    }

    /** Una libreta sobre el ARCHIVO de prueba. `falla` = la operación cuya transacción truena antes del commit. */
    private fun libreta(proceso: String = Libreta.PROCESO_ID, falla: String? = null): Libreta {
        val db = LibretaDatabase.constructor(context, archivo).allowMainThreadQueries().build().also { abiertas += it }
        return Libreta(db, { reloj }, { pared }, proceso) { op -> if (op == falla) throw IllegalStateException("falla inyectada") }
    }

    private fun reabrir(l: Libreta, proceso: String = Libreta.PROCESO_ID, falla: String? = null): Libreta {
        l.cerrar()
        return libreta(proceso, falla)
    }

    private fun venta(venue: String = "venue-1", posId: String = "1001", origen: Origen = Origen.VINCULADO_AL_POS) =
        IntentoEntity(
            attemptId = AttemptId.nuevo().valor,
            operacion = Operacion.VENTA,
            venueId = venue,
            importeCentavos = 12_300,
            vinculado = origen == Origen.VINCULADO_AL_POS,
            posId = posId,
            serieBlumon = "9000000001",
            ambiente = Ambiente.SANDBOX,
            versionSdk = "fase2",
            origen = origen,
        )

    private fun cancelacionDe(original: IntentoEntity, venue: String = original.venueId, posId: String = original.posId) =
        venta(venue = venue, posId = posId).copy(operacion = Operacion.CANCELACION, operacionOriginal = original.attemptId)

    private val tarjeta = "a".repeat(64)
    private val lecturaDeLaVenta = "b".repeat(64)

    private fun datos(huellaTarjeta: String = tarjeta, huellaLectura: String = lecturaDeLaVenta, contador: Long? = 357) =
        DatosDelEnvio(
            ksnBase = "FFFF9876543210E00000", contadorUsado = contador, marca = Marca.VISA, medio = Medio.PLASTICO,
            bin = "400000", ultimos4 = "0010", paisEmisor = "0484", huellaTarjeta = huellaTarjeta, huellaLectura = huellaLectura,
        )

    private fun IntentoEntity.id() = AttemptId(attemptId)

    /** Bloque 1b · fila 11: cada venta enviada con su propia lectura (el folio, único); `lectura` la fija a propósito. */
    private fun enviada(l: Libreta, v: IntentoEntity = venta(), lectura: String = v.attemptId): IntentoEntity {
        assertTrue(l.anotar(v))
        assertTrue(l.marcarEnviado(v.id(), reloj, datos(huellaLectura = lectura)))
        return v
    }

    private fun aprobada(l: Libreta, v: IntentoEntity = venta(), lectura: String = v.attemptId): IntentoEntity {
        enviada(l, v, lectura)
        assertEquals(Arbitraje.Vigente, l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3"))
        return v
    }

    private fun reclamada(l: Libreta): IntentoEntity {
        val v = enviada(l)
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(v.id()))
        assertTrue(l.reclamarReverso(v.id()))
        return v
    }

    private fun falla(bloque: () -> Unit) {
        val e = runCatching(bloque).exceptionOrNull()
        assertTrue("debió tronar la falla inyectada: $e", e is IllegalStateException && e.message == "falla inyectada")
    }

    private val ksn = "FFFF9876543210E00000".hexABytes()

    /** Un id con la forma vieja (el UUID de 36 con guiones): Room lo lee, `AttemptId` lo rechaza. */
    private val ID_DE_36 = "0f8fad5b-d9cb-469f-a165-b0867728950e"

    // ---- anotar y la base ----

    @Test fun `anotar dos veces da falso`() {
        val l = libreta()
        val v = venta()
        assertTrue(l.anotar(v))
        assertFalse(l.anotar(v))
        assertFalse(l.anotar(v.copy(importeCentavos = 1)))
        assertEquals(12_300L, l.buscar(v.id())!!.importeCentavos)
        assertEquals(Libreta.PROCESO_ID, l.buscar(v.id())!!.procesoId)
    }

    @Test fun `la base vive en noBackupFilesDir`() {
        val nombre = "libreta-${UUID.randomUUID()}.db"
        val l = Libreta.abrir(context, nombre)
        var error: Throwable? = null
        var journal = ""
        var synchronous = -1
        thread {
            runCatching {
                assertTrue(l.anotar(venta()))
                val sql = l.db.openHelper.writableDatabase
                sql.query("PRAGMA journal_mode").use { it.moveToFirst(); journal = it.getString(0) }
                sql.query("PRAGMA synchronous").use { it.moveToFirst(); synchronous = it.getInt(0) }
            }.onFailure { error = it }
        }.join()
        error?.let { throw it }
        l.cerrar()
        assertTrue(File(context.noBackupFilesDir, nombre).exists())
        assertFalse(context.getDatabasePath(nombre).exists())
        assertEquals("truncate", journal.lowercase())
        assertEquals(2, synchronous) // FULL
    }

    @Test fun `la libreta no tiene columnas de pan ni track`() {
        val prohibidas = listOf("pan", "track", "banda", "emv", "tags", "holder", "token", "ipek", "llave", "cripto", "cvv")
        val columnas = (IntentoEntity::class.java.declaredFields + ContadorEntity::class.java.declaredFields)
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name.lowercase() }
        assertTrue(columnas.contains("huellatarjeta") && columnas.contains("ksnbasehex"))
        for (c in columnas) for (p in prohibidas) assertFalse("columna $c", c.contains(p))
    }

    /**
     * Ola final · 3: `existeLectura` busca la huella de la lectura en cada cancelación; sin índice recorre toda la tabla. El
     * índice existe en la base que abre Room y en el esquema exportado (el v1 nunca ha estado en un aparato).
     */
    @Test fun `la huella de la lectura tiene indice`() {
        val l = libreta()
        val indices = mutableListOf<String>()
        l.db.openHelper.writableDatabase.query("PRAGMA index_list(intentos)").use { c ->
            while (c.moveToNext()) indices += c.getString(c.getColumnIndexOrThrow("name"))
        }
        assertTrue("$indices", "index_intentos_huellaLectura" in indices)
        val esquema = File("schemas/com.avoqado.cobropropio.libreta.LibretaDatabase/1.json").readText()
        assertTrue("CREATE INDEX IF NOT EXISTS `index_intentos_huellaLectura` ON `\${TABLE_NAME}` (`huellaLectura`)" in esquema)
    }

    @Test fun `un segundo motor sobre la misma libreta no se puede crear`() {
        val l = libreta()
        l.tomarDueno()
        assertTrue(runCatching { l.tomarDueno() }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun `la libreta rechaza un campo con forma de pan`() {
        val l = libreta()
        val v = venta()
        assertTrue(l.anotar(v))
        val e = runCatching { l.marcarEnviado(v.id(), reloj, datos().copy(bin = "4000001234567899")) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        assertFalse(e!!.message.orEmpty().contains("4000001234567899"))
        assertEquals(EstadoDelIntento.ANOTADO, l.buscar(v.id())!!.estado)
    }

    /** r2 familia C: la última barrera. Un importe parcial sólo se guarda si `0 < parcial < importe`; nunca un número sin cotejar. */
    @Test fun `la libreta no guarda un importe parcial fuera de rango`() {
        val l = libreta()
        val v = enviada(l)
        for (malo in listOf(0L, v.importeCentavos, v.importeCentavos + 1, 411111111111111L)) {
            val e = runCatching { l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(parcialImporteCentavos = malo) } }.exceptionOrNull()
            assertTrue("$malo", e is IllegalArgumentException)
            assertFalse(e!!.message.orEmpty().contains("$malo"))
        }
        assertNull(l.buscar(v.id())!!.parcialImporteCentavos)
        assertEquals(60L, l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(parcialImporteCentavos = 60) }!!.parcialImporteCentavos)
    }

    // ---- bloque 2, chip con NIP: `cierreDelChip` y `entrada` ----

    private val evidencia = EvidenciaDelChip(EntregaAlChip.COMPLETA, RegresoDelChip.Ok(TipoDeCriptograma.TC))

    /** R6: lo que haga el chip no cambia el estado ni el reverso de la fila; todo lo demás queda como estaba. */
    @Test fun `p8c guardarCierreDelChip escribe una vez en cualquier estado sin cambiar estado ni reverso`() {
        val l = libreta()
        val anotada = venta().also { assertTrue(l.anotar(it)) }
        val conReverso = enviada(l).also { assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(it.id())) }
        val noSalio = venta().also {
            assertTrue(l.anotar(it))
            l.transicionar(it.id(), EstadoDelIntento.ANOTADO) { f -> f.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.PLAZO) }
        }
        val casos = listOf(
            anotada to (EstadoDelIntento.ANOTADO to EstadoDelReverso.NINGUNO),
            conReverso to (EstadoDelIntento.ENVIADO to EstadoDelReverso.COMPROMETIDO),
            aprobada(l) to (EstadoDelIntento.APROBADO to EstadoDelReverso.NINGUNO),
            noSalio to (EstadoDelIntento.NO_SALIO to EstadoDelReverso.NINGUNO),
        )
        for ((v, esperado) in casos) {
            val antes = l.buscar(v.id())!!
            assertEquals(esperado, antes.estado to antes.reverso)
            reloj += 10
            l.guardarCierreDelChip(v.id(), evidencia, CierreDelLector.ACREDITADO)
            assertEquals(
                antes.copy(cierreDelChip = "COMPLETA|OK:TC", lectorCierre = CierreDelLector.ACREDITADO, actualizadoEnMs = reloj),
                l.buscar(v.id()),
            )
        }
        val ajeno = AttemptId.nuevo()
        l.guardarCierreDelChip(ajeno, evidencia, CierreDelLector.ACREDITADO)
        assertNull("sin fila no crea ninguna", l.buscar(ajeno))
    }

    @Test fun `p8d la segunda escritura no pisa la primera`() {
        val l = libreta()
        val v = aprobada(l)
        l.guardarCierreDelChip(v.id(), evidencia, CierreDelLector.ACREDITADO)
        val primera = l.buscar(v.id())
        reloj += 10
        l.guardarCierreDelChip(v.id(), evidencia, CierreDelLector.ACREDITADO)
        l.guardarCierreDelChip(v.id(), EvidenciaDelChip(EntregaAlChip.SIN_RESPUESTA, RegresoDelChip.Retirada), CierreDelLector.SIN_ACREDITAR)
        l.guardarCierreDelChip(v.id(), null, CierreDelLector.NO_SE_ABRIO)
        assertEquals(primera, l.buscar(v.id()))
    }

    @Test fun `p8e el cierre del lector se pone solo si estaba vacio`() {
        val l = libreta()
        val v = aprobada(l)
        l.guardarCierreDelLector(v.id(), CierreDelLector.SIN_ACREDITAR)
        l.guardarCierreDelChip(v.id(), evidencia, CierreDelLector.ACREDITADO)
        val f = l.buscar(v.id())!!
        assertEquals(CierreDelLector.SIN_ACREDITAR, f.lectorCierre)
        assertEquals("COMPLETA|OK:TC", f.cierreDelChip)
    }

    /** Y la evidencia que llega después todavía entra. */
    @Test fun `p8f sin evidencia solo pone el cierre del lector`() {
        val l = libreta()
        val v = aprobada(l)
        l.guardarCierreDelChip(v.id(), null, CierreDelLector.ACREDITADO)
        assertEquals(CierreDelLector.ACREDITADO, l.buscar(v.id())!!.lectorCierre)
        assertNull(l.buscar(v.id())!!.cierreDelChip)
        l.guardarCierreDelChip(v.id(), evidencia, CierreDelLector.ACREDITADO)
        assertEquals("COMPLETA|OK:TC", l.buscar(v.id())!!.cierreDelChip)
    }

    /** Un código del kernel que no cabe en la forma: si lanzara, quien lo reintenta lo haría para siempre. */
    @Test fun `p8g un regreso fuera de forma no lanza y solo pone el cierre del lector`() {
        val l = libreta()
        val v = aprobada(l)
        val rara = EvidenciaDelChip(EntregaAlChip.COMPLETA, RegresoDelChip.Codigo(1_234_567))
        assertNull(runCatching { l.guardarCierreDelChip(v.id(), rara, CierreDelLector.ACREDITADO) }.exceptionOrNull())
        val f = l.buscar(v.id())!!
        assertNull(f.cierreDelChip)
        assertEquals(CierreDelLector.ACREDITADO, f.lectorCierre)
    }

    @Test fun `p9a marcarEnviado congela la entrada y nadie la cambia despues`() {
        val l = libreta()
        val v = venta()
        assertTrue(l.anotar(v))
        assertTrue(l.marcarEnviado(v.id(), reloj, datos().copy(entrada = Entrada.CHIP)))
        assertEquals(Entrada.CHIP, l.buscar(v.id())!!.entrada)
        for (otra in listOf(Entrada.SIN_CONTACTO, null)) {
            val e = runCatching { l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(entrada = otra) } }.exceptionOrNull()
            assertTrue("$otra: $e", e is IllegalStateException && e.message == "entrada se fija una vez")
        }
        assertEquals(Arbitraje.Vigente, l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3"))
        assertEquals(Entrada.CHIP, l.buscar(v.id())!!.entrada)
    }

    /** Una fila de antes de la columna (NULL en el disco) se lee y sigue su camino. */
    @Test fun `p9b una fila vieja sin entrada se lee null`() {
        val l = libreta()
        val v = enviada(l)
        l.db.openHelper.writableDatabase.query("SELECT entrada FROM intentos WHERE attemptId = ?", arrayOf(v.attemptId)).use {
            assertTrue(it.moveToFirst() && it.isNull(0))
        }
        assertNull(l.buscar(v.id())!!.entrada)
        assertEquals(Arbitraje.Vigente, l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3"))
        assertNull(l.buscar(v.id())!!.entrada)
    }

    /** La última barrera para cualquier otro escritor: la columna sólo lleva el vocabulario de la evidencia. */
    @Test fun `privacidad un cierreDelChip fuera de forma no se guarda`() {
        val l = libreta()
        val v = aprobada(l)
        for (malo in listOf("COMPLETA|OK:TC|9F26", "COMPLETA|CODIGO:1234567", "4000001234567899", "")) {
            val e = runCatching { l.transicionar(v.id(), EstadoDelIntento.APROBADO) { it.copy(cierreDelChip = malo) } }.exceptionOrNull()
            assertTrue("$e", e is IllegalArgumentException && e.message == "cierreDelChip sin forma")
        }
        assertNull(l.buscar(v.id())!!.cierreDelChip)
    }

    // ---- meses (bloque 3) ----

    /** El plazo es parte de lo que se manda al banco: la fila nunca dice otro. Tampoco pasa de contado a un plazo. */
    @Test fun `msi2 los meses se fijan al anotar y nadie los cambia despues`() {
        val l = libreta()
        for ((alAnotar, otros) in listOf(3 to listOf(6, null), null to listOf(3))) {
            val v = enviada(l, venta().copy(meses = alAnotar))
            for (otro in otros) {
                val e = runCatching { l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(meses = otro) } }.exceptionOrNull()
                assertTrue("de $alAnotar a $otro: $e", e is IllegalStateException && e.message == "meses se fija al anotar")
            }
            assertEquals(Arbitraje.Vigente, l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3"))
            val f = l.buscar(v.id())!!
            assertEquals(EstadoDelIntento.APROBADO, f.estado)
            assertEquals(alAnotar, f.meses)
        }
    }

    /** La última barrera para cualquier otro escritor: un plazo de la lista, y sólo en una venta. */
    @Test fun `msi3 un plazo fuera de la lista o en una cancelacion ni se guarda ni se lee`() {
        fun rechaza(bloque: () -> Unit) {
            val e = runCatching(bloque).exceptionOrNull()
            assertTrue("$e", e is IllegalArgumentException && e.message == "meses fuera de la lista")
        }
        val l = libreta()
        val mala = venta().copy(meses = 5)
        rechaza { l.anotar(mala) }
        assertNull(l.buscar(mala.id()))

        val original = aprobada(l, venta().copy(meses = 3))
        val c = cancelacionDe(original)
        rechaza { l.anotarCancelacion(c.copy(meses = 3), original.ambito()) }
        assertNull(l.buscar(c.id()))
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(c, original.ambito()))
        assertNull("la de una venta a meses se anota sin plazo", l.buscar(c.id())!!.meses)

        l.db.openHelper.writableDatabase.execSQL("UPDATE intentos SET meses = 5 WHERE attemptId = ?", arrayOf(original.attemptId))
        val antes = cruda(l, original.attemptId)
        reloj += 1 // una escritura cambiaría `actualizadoEnMs`
        assertThrows(FilaIlegible::class.java) { l.buscar(original.id()) }
        assertThrows(FilaIlegible::class.java) { l.transicionar(original.id(), EstadoDelIntento.APROBADO) { it.copy(estado = EstadoDelIntento.NO_SE) } }
        assertEquals("la fila ilegible no se toca", antes, cruda(l, original.attemptId))
    }

    // ---- contador ----

    @Test fun `reservar contador respeta ultimo de Blumon mas uno`() {
        val l = libreta()
        l.dao.guardarContador(ContadorEntity(Dukpt.baseCanonica(ksn), 90))
        assertEquals(101L, l.reservarContador(ksn, 100))
    }

    @Test fun `base sin historial arranca en ultimo de Blumon mas 256`() {
        val l = libreta()
        assertEquals(100L + Libreta.SALTO_SIN_HISTORIAL, l.reservarContador(ksn, 100))
        assertEquals(357L, l.reservarContador(ksn, 100))
    }

    @Test fun `reservar nunca baja`() {
        var l = libreta()
        assertEquals(356L, l.reservarContador(ksn, 100))
        assertEquals(357L, l.reservarContador(ksn, 5))
        l = reabrir(l)
        assertEquals(358L, l.reservarContador(ksn, 0))
        assertEquals(401L, l.reservarContador(ksn, 400))
    }

    @Test fun `reservar por base canonica`() {
        val l = libreta()
        assertEquals(356L, l.reservarContador(Dukpt.ksnCon(ksn, 7), 100))
        assertEquals(357L, l.reservarContador(Dukpt.ksnCon(ksn, 99), 100)) // misma base, otro contador en el KSN
        val otra = "FFFF9876543211E00000".hexABytes()
        assertEquals(356L, l.reservarContador(otra, 100))
    }

    @Test fun `salto que pasa del maximo da CONTADOR_AGOTADO`() {
        val l = libreta()
        assertNull(l.reservarContador(ksn, Dukpt.CONTADOR_MAXIMO - 100L))
        assertNull(l.dao.contador(Dukpt.baseCanonica(ksn)))
    }

    @Test fun `contador agotado da null`() {
        val l = libreta()
        l.dao.guardarContador(ContadorEntity(Dukpt.baseCanonica(ksn), Dukpt.CONTADOR_MAXIMO.toLong()))
        assertEquals(Dukpt.CONTADOR_MAXIMO.toLong(), l.reservarContador(ksn, 1))
        assertNull(l.reservarContador(ksn, 1))
        assertNull(l.reservarContador(ksn, -1))
        assertNull(l.reservarContador("FFFF9876543210A00000".hexABytes(), Dukpt.CONTADOR_MAXIMO.toLong()))
    }

    // ---- antes de salir ----

    @Test fun `corte antes de salir gana a marcarEnviado y al reves`() {
        val l = libreta()
        val a = venta()
        assertTrue(l.anotar(a))
        assertTrue(l.vetarPorCorte(a))
        assertTrue(l.buscar(a.id())!!.cortarAntesDeSalir)
        assertFalse(l.marcarEnviado(a.id(), reloj, datos()))
        assertEquals(EstadoDelIntento.NO_SALIO, l.buscar(a.id())!!.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, l.buscar(a.id())!!.motivoNoSalio)

        val b = venta()
        assertTrue(l.anotar(b))
        assertTrue(l.marcarEnviado(b.id(), reloj, datos()))
        assertFalse(l.vetarPorCorte(b))
        val fila = l.buscar(b.id())!!
        assertEquals(EstadoDelIntento.ENVIADO, fila.estado)
        assertFalse(fila.cortarAntesDeSalir)
        assertEquals(reloj, fila.enviadoEnMs)
        assertEquals(357L, fila.contadorUsado)
        assertEquals("0010", fila.ultimos4)
    }

    /** Regla C: el veto también se escribe sin fila, y `anotar` lo arbitra; un `NO_SALIO` ya es veto; lo demás no se toca. */
    @Test fun `vetar por corte sin fila deja el veto y anotar pierde contra el`() {
        val l = libreta()
        val a = venta()
        assertTrue(l.vetarPorCorte(a))
        val vetada = l.buscar(a.id())!!
        assertEquals(EstadoDelIntento.NO_SALIO, vetada.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, vetada.motivoNoSalio)
        assertTrue(vetada.cortarAntesDeSalir)
        assertEquals(Libreta.PROCESO_ID, vetada.procesoId)
        assertFalse(l.anotar(a))
        assertTrue(l.vetarPorCorte(a)) // otra vez: ya está
        assertEquals(vetada, l.buscar(a.id()))

        val sinRed = venta()
        assertTrue(l.anotar(sinRed))
        l.transicionar(sinRed.id(), EstadoDelIntento.ANOTADO) { it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.SIN_RED) }
        assertTrue(l.vetarPorCorte(sinRed))
        assertEquals(MotivoNoSalio.SIN_RED, l.buscar(sinRed.id())!!.motivoNoSalio)

        val ap = aprobada(l)
        assertFalse(l.vetarPorCorte(ap))
        assertEquals(EstadoDelIntento.APROBADO, l.buscar(ap.id())!!.estado)
    }

    @Test fun `transicionar es un CAS sobre el estado`() {
        val l = libreta()
        val v = enviada(l)
        assertNull(l.transicionar(v.id(), EstadoDelIntento.ANOTADO) { it.copy(estado = EstadoDelIntento.NO_SE) })
        val f = l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) }
        assertEquals(EstadoDelIntento.NO_SE, f!!.estado)
        assertEquals(EstadoDelIntento.NO_SE, l.buscar(v.id())!!.estado)
    }

    // ---- arbitraje ----

    @Test fun `guardar aprobacion despues del compromiso es Tardia`() {
        val l = libreta()
        val v = enviada(l)
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(v.id()))
        assertEquals(Arbitraje.Tardia, l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3"))
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.ENVIADO, f.estado)
        assertNull(f.operationNumber)
        assertEquals(1_234_567L, f.evidenciaTardiaOperacion)
        assertEquals("A1B2C3", f.evidenciaTardiaAutorizacion)
    }

    @Test fun `guardar rechazo despues del compromiso es Tardia`() {
        val l = libreta()
        val v = enviada(l)
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(v.id()))
        assertEquals(Arbitraje.Tardia, l.guardarRechazo(v.id(), "05", "No aprobada"))
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.ENVIADO, f.estado)
        assertNull(f.codigo)
    }

    @Test fun `comprometer con aprobacion vigente da YaResuelta`() {
        val l = libreta()
        val v = aprobada(l)
        val r = l.comprometerAReversar(v.id())
        assertTrue(r is Arbitraje.YaResuelta)
        assertEquals(EstadoDelIntento.APROBADO, (r as Arbitraje.YaResuelta).fila.estado)
        assertEquals(EstadoDelReverso.NINGUNO, l.buscar(v.id())!!.reverso)
        assertEquals(OrigenDeLaAprobacion.BANCO, l.buscar(v.id())!!.origenDeLaAprobacion)

        val rechazada = enviada(l)
        assertEquals(Arbitraje.Vigente, l.guardarRechazo(rechazada.id(), "51", "Fondos insuficientes"))
        assertTrue(l.comprometerAReversar(rechazada.id()) is Arbitraje.YaResuelta)
        assertTrue(l.guardarAprobacion(rechazada.id(), 9, null) is Arbitraje.YaResuelta)
        assertEquals(EstadoDelIntento.RECHAZADO, l.buscar(rechazada.id())!!.estado)
    }

    @Test fun `reclamar sin comprometer da falso`() {
        val l = libreta()
        val v = enviada(l)
        assertFalse(l.reclamarReverso(v.id()))
        assertEquals(EstadoDelReverso.PENDIENTE, l.buscar(v.id())!!.reverso) // Task 6: la venta salió con el pendiente
    }

    // ---- Task 6: el pendiente antes de mandar (corrección #1 y C1) ----

    @Test fun `aprobacion normal sobre PENDIENTE`() {
        val l = libreta()
        val v = enviada(l)
        assertEquals("la venta sale con el pendiente puesto", EstadoDelReverso.PENDIENTE, l.buscar(v.id())!!.reverso)
        assertEquals(Arbitraje.Vigente, l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3"))
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.APROBADO, f.estado)
        assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
        assertEquals(EstadoDelRegistro.PENDIENTE, f.registro)
        assertEquals(1_234_567L, f.operationNumber)
    }

    @Test fun `rechazo normal sobre PENDIENTE`() {
        val l = libreta()
        val v = enviada(l)
        assertEquals(EstadoDelReverso.PENDIENTE, l.buscar(v.id())!!.reverso)
        assertEquals(Arbitraje.Vigente, l.guardarRechazo(v.id(), "51", "Fondos insuficientes"))
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.RECHAZADO, f.estado)
        assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
        assertEquals("51", f.codigo)
    }

    @Test fun `comoHuerfana de ENVIADO + PENDIENTE da NO_SE + NINGUNO, sin reporte de reverso`() {
        var l = libreta()
        val v = enviada(l)
        assertEquals(EstadoDelReverso.PENDIENTE, l.buscar(v.id())!!.reverso)
        l = reabrir(l, proceso = UUID.randomUUID().toString()) // el proceso murió con la venta salida
        assertEquals(listOf(v.attemptId), l.recuperarAlArrancar { emptyList() }.map { it.valor })
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
        assertFalse(f.pudoEntrar)
        assertFalse(f.reversoSalio)
        assertEquals(EstadoDelReporte.NO_APLICA, f.reporte)
        assertNull(f.resultadoParaReportar)
        assertTrue(l.pendientesDeReporte().isEmpty())
        assertTrue(l.recuperarAlArrancar { emptyList() }.isEmpty()) // idempotente
    }

    // ---- Task 6: el compromiso y la vuelta 1 en UNA transacción ----

    @Test fun `comprometerYReclamar antes de t0+40 reclama la vuelta 1 en la misma escritura`() {
        val l = libreta()
        val v = enviada(l)
        val t0 = reloj
        reloj = t0 + 39_999
        assertEquals(Compromiso.RECLAMADO, l.comprometerYReclamar(v.id(), t0, tokenRechazado = false))
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.ENVIADO, f.estado)
        assertEquals(EstadoDelReverso.RECLAMADO, f.reverso)
        assertEquals(pared.toString(), f.reclamadoEnIso)
        assertFalse("la vuelta 1 ya va reclamada: nadie la vuelve a reclamar", l.reclamarReverso(v.id()))
    }

    @Test fun `comprometerYReclamar a t0+40 o con el token rechazado no se compromete`() {
        val l = libreta()
        val t0 = reloj
        val tarde = enviada(l)
        val conTokenRechazado = enviada(l)
        reloj = t0 + 40_000
        assertEquals(Compromiso.INCIERTA, l.comprometerYReclamar(tarde.id(), t0, tokenRechazado = false))
        reloj = t0 + 1_000
        assertEquals(Compromiso.INCIERTA, l.comprometerYReclamar(conTokenRechazado.id(), t0, tokenRechazado = true))
        for (v in listOf(tarde, conTokenRechazado)) {
            val f = l.buscar(v.id())!!
            assertEquals(EstadoDelIntento.NO_SE, f.estado)
            assertEquals("sin reverso: no queda una intención huérfana", EstadoDelReverso.NINGUNO, f.reverso)
            assertFalse(f.reversoSalio)
            assertEquals(EstadoDelReporte.NO_APLICA, f.reporte)
            assertFalse(l.reclamarReverso(v.id()))
        }
    }

    @Test fun `comprometerYReclamar con la venta ya resuelta o de otro proceso no toca nada`() {
        var l = libreta()
        val aprobada = aprobada(l)
        assertEquals(Compromiso.YA_RESUELTA, l.comprometerYReclamar(aprobada.id(), reloj, tokenRechazado = false))
        assertEquals(EstadoDelIntento.APROBADO, l.buscar(aprobada.id())!!.estado)
        assertEquals(EstadoDelReverso.NINGUNO, l.buscar(aprobada.id())!!.reverso)

        val ajena = enviada(l)
        l = reabrir(l, proceso = UUID.randomUUID().toString())
        assertEquals(Compromiso.YA_RESUELTA, l.comprometerYReclamar(ajena.id(), reloj, tokenRechazado = false))
        assertEquals(EstadoDelIntento.ENVIADO, l.buscar(ajena.id())!!.estado)
        assertEquals(EstadoDelReverso.PENDIENTE, l.buscar(ajena.id())!!.reverso)
    }

    @Test fun `cerrarVuelta acumula reversoSalio`() {
        val l = libreta()
        val v = enviada(l)
        assertEquals(Compromiso.RECLAMADO, l.comprometerYReclamar(v.id(), reloj, tokenRechazado = false))
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("68", false, pared), null, null, salio = true))
        assertTrue(l.buscar(v.id())!!.reversoSalio)
        assertTrue(l.reclamarReverso(v.id()))
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.NoEnviado, null, null, salio = false))
        assertTrue("una vuelta que no salió no borra la que sí salió", l.buscar(v.id())!!.reversoSalio)
    }

    // ---- vueltas del reverso ----

    @Test fun `cierre del reverso atomico con falla inyectada`() {
        var l = libreta()
        val v = reclamada(l)
        l = reabrir(l, falla = "cerrarVuelta")
        falla { l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, null, salio = false) }
        l = reabrir(l)
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelReverso.RECLAMADO, f.reverso)
        assertEquals(EstadoDelReporte.NO_APLICA, f.reporte)
        assertNull(f.resultadoParaReportar)
        assertNull(f.horaObservadaIso)
    }

    @Test fun `reverso confirmado y reporte pendiente sobreviven al reabrir`() {
        var l = libreta()
        val v = reclamada(l)
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, null, salio = false))
        assertFalse(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, null, salio = false))
        l = reabrir(l)
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelReverso.CONFIRMADO, f.reverso)
        assertEquals(EstadoDelReporte.PENDIENTE, f.reporte)
        assertEquals(ResultadoParaReportar.CONFIRMADO, f.resultadoParaReportar)
        assertEquals(pared.toString(), f.horaObservadaIso)
        assertEquals(EstadoDelIntento.ENVIADO, f.estado)
        assertEquals(listOf(v.attemptId), l.pendientesDeReporte().map { it.attemptId })
    }

    @Test fun `pudoEntrar solo sube y un RECHAZADO con pudoEntrar se reporta como PUDO_ENTRAR`() {
        val l = libreta()
        val v = reclamada(l)
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("68", false, pared), null, null, salio = false))
        assertTrue(l.buscar(v.id())!!.pudoEntrar)
        assertEquals(EstadoDelReverso.NO_CONCLUYENTE, l.buscar(v.id())!!.reverso)
        assertTrue(l.reclamarReverso(v.id()))
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("TX_008", true, pared), null, null, salio = false))
        assertTrue(l.buscar(v.id())!!.pudoEntrar)
        assertTrue(l.reclamarReverso(v.id()))
        assertTrue(
            l.cerrarVuelta(v.id(), ClaseDelReverso.Rechazado("TX_007", pared), ResultadoParaReportar.RECHAZADO, EstadoDelIntento.NO_SE, salio = false),
        )
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelReverso.RECHAZADO, f.reverso)
        assertEquals(ResultadoParaReportar.PUDO_ENTRAR, f.resultadoParaReportar)
        assertEquals("TX_007", f.ultimoCodigoReverso)
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
    }

    /** Bloque 1b · fila 14: lo que promete el KDoc (`IntentoEntity.pudoEntrar`, «sólo sube») vale para TODO escritor. */
    @Test fun `transicionar no baja pudoEntrar`() {
        val l = libreta()
        val v = reclamada(l)
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("68", false, pared), null, null, salio = false))
        val antes = l.buscar(v.id())!!
        assertTrue(antes.pudoEntrar)
        val e = runCatching { l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(pudoEntrar = false) } }.exceptionOrNull()
        assertTrue("$e", e is IllegalStateException)
        assertEquals("la fila no cambia", antes, l.buscar(v.id()))
        // Copiarlo (o subirlo) sí se puede.
        assertNotNull(l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) })
        assertTrue(l.buscar(v.id())!!.pudoEntrar)
    }

    /** Bloque 1b · fila 14: la base DUKPT, el contador usado y la huella de la lectura se escriben UNA vez (al salir). */
    @Test fun `ksnBase contadorUsado y huellaLectura se fijan una vez`() {
        val l = libreta()
        val v = enviada(l)
        val antes = l.buscar(v.id())!!
        val cambios = listOf<(IntentoEntity) -> IntentoEntity>(
            { it.copy(ksnBase = null) },
            { it.copy(ksnBase = "FFFF9876543210A00000") },
            { it.copy(contadorUsado = null) },
            { it.copy(contadorUsado = 1) },
            { it.copy(huellaLectura = null) },
            { it.copy(huellaLectura = "c".repeat(64)) },
        )
        for ((i, cambio) in cambios.withIndex()) {
            val e = runCatching { l.transicionar(v.id(), EstadoDelIntento.ENVIADO, cambio) }.exceptionOrNull()
            assertTrue("cambio $i: $e", e is IllegalStateException)
            assertEquals("cambio $i: la fila no cambia", antes, l.buscar(v.id()))
        }
        // Volver a escribir el MISMO valor sí se puede (todo escritor copia la fila).
        assertNotNull(l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) })
        assertEquals(antes.contadorUsado, l.buscar(v.id())!!.contadorUsado)
    }

    @Test fun `cerrar vuelta desde NO_CONCLUYENTE al techo`() {
        val l = libreta()
        val v = reclamada(l)
        val hora = pared
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("TX_008", true, hora), null, null, salio = false))
        pared = pared.plusSeconds(40)
        assertTrue(
            l.cerrarVuelta(v.id(), ClaseDelReverso.NoEnviado, ResultadoParaReportar.RECHAZADO, EstadoDelIntento.NO_SE, salio = false),
        )
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelReverso.NO_CONCLUYENTE, f.reverso)
        assertFalse(f.pudoEntrar)
        assertEquals(EstadoDelReporte.PENDIENTE, f.reporte)
        assertEquals(ResultadoParaReportar.RECHAZADO, f.resultadoParaReportar)
        assertEquals("TX_008", f.codigoParaReportar)
        assertEquals(hora.toString(), f.horaObservadaIso)
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
    }

    @Test fun `cerrar sin vuelta desde COMPROMETIDO`() {
        val l = libreta()
        val v = enviada(l)
        assertFalse(l.cerrarSinVuelta(v.id()))
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(v.id()))
        assertTrue(l.cerrarSinVuelta(v.id()))
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(EstadoDelReporte.NO_APLICA, f.reporte)
        assertNull(f.resultadoParaReportar)
        assertFalse(f.pudoEntrar)

        val w = reclamada(l)
        assertFalse(l.cerrarSinVuelta(w.id()))
    }

    /** Bloque S (D-4): el acuse cierra el reporte en una transacción y nunca cambia el estado del intento. */
    @Test fun `aplicar acuse cierra el reporte en la misma transaccion sin cambiar el estado`() {
        var l = libreta()
        val v = reclamada(l)
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio = true))
        l = reabrir(l, falla = "aplicarAcuse")
        falla { l.aplicarAcuse(v.id(), ResultadoParaReportar.CONFIRMADO, EstadoDelReversoEnServidor.REVERSED, EstadoDelReporte.ENTREGADO) }
        l = reabrir(l)
        var f = l.buscar(v.id())!!
        assertEquals(EstadoDelReporte.PENDIENTE, f.reporte)
        assertNull(f.estadoEnServidor)
        assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)

        f = l.aplicarAcuse(v.id(), ResultadoParaReportar.CONFIRMADO, EstadoDelReversoEnServidor.REVERSED, EstadoDelReporte.ENTREGADO)!!
        assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
        l = reabrir(l)
        f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
        assertEquals(EstadoDelReporte.ENTREGADO, f.reporte)
        assertEquals(EstadoDelReversoEnServidor.REVERSED, f.estadoEnServidor)
        assertTrue(l.pendientesDeReporte().isEmpty())

        // `reversing` sólo entrega: el estado no cambia.
        val w = reclamada(l)
        assertTrue(l.cerrarVuelta(w.id(), ClaseDelReverso.Reintentar("68", false, pared), ResultadoParaReportar.PUDO_ENTRAR, EstadoDelIntento.NO_SE, salio = false))
        f = l.aplicarAcuse(w.id(), ResultadoParaReportar.PUDO_ENTRAR, EstadoDelReversoEnServidor.REVERSING, EstadoDelReporte.ENTREGADO)!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(EstadoDelReporte.ENTREGADO, f.reporte)
        assertNull(l.aplicarAcuse(AttemptId.nuevo(), ResultadoParaReportar.CONFIRMADO, null, EstadoDelReporte.ENTREGADO))
    }

    /**
     * Task 10 (m1 de la Task 9): «No se cobró» (`NO_SE_COBRO`) sólo con el reverso salido. La guarda vive en `guardar`, el único que
     * puede escribirlo (las altas sólo crean `ANOTADO` o `NO_SALIO`): ningún atajo la salta. Truena y la fila no cambia.
     */
    @Test fun `NO_SE_COBRO sin reverso salido truena y la fila no cambia`() {
        val l = libreta()
        val v = reclamada(l)
        val e = runCatching {
            l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio = false)
        }.exceptionOrNull()
        assertTrue("debió tronar la guarda: $e", e is IllegalStateException && e.message == "NO_SE_COBRO sin reverso salido")
        assertEquals(EstadoDelIntento.ENVIADO, l.buscar(v.id())!!.estado)

        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio = true))
        val f = l.buscar(v.id())!!
        assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
        assertTrue(f.reversoSalio)
    }

    /** La columna `reversoSalio` llegó con DEFAULT 0: una fila de antes, ya en `NO_SE_COBRO` con false, sigue recibiendo su acuse. */
    @Test fun `una fila vieja en NO_SE_COBRO sin reverso salido sigue recibiendo su acuse`() {
        val l = libreta()
        val v = reclamada(l)
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio = true))
        abiertas.last().openHelper.writableDatabase.execSQL("UPDATE intentos SET reversoSalio = 0 WHERE attemptId = ?", arrayOf(v.attemptId))
        assertFalse(l.buscar(v.id())!!.reversoSalio)

        val f = l.aplicarAcuse(v.id(), ResultadoParaReportar.CONFIRMADO, EstadoDelReversoEnServidor.REVERSED, EstadoDelReporte.ENTREGADO)!!
        assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
        assertEquals(EstadoDelReporte.ENTREGADO, f.reporte)
    }

    @Test fun `aplicar acuse es un CAS sobre el reporte pendiente y el resultado acusado`() {
        val l = libreta()
        val v = reclamada(l)
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("68", false, pared), ResultadoParaReportar.PUDO_ENTRAR, EstadoDelIntento.NO_SE, salio = false))
        // Llega una obligación más nueva (CONFIRMADO) antes que el acuse del PUDO_ENTRAR.
        assertTrue(l.reclamarReverso(v.id()))
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio = true))
        assertNull(l.aplicarAcuse(v.id(), ResultadoParaReportar.PUDO_ENTRAR, EstadoDelReversoEnServidor.REVERSING, EstadoDelReporte.ENTREGADO))
        var f = l.buscar(v.id())!!
        assertEquals(EstadoDelReporte.PENDIENTE, f.reporte)
        assertNull(f.estadoEnServidor)
        // El acuse del CONFIRMADO sí aplica, y un segundo acuse igual ya no encuentra nada pendiente.
        f = l.aplicarAcuse(v.id(), ResultadoParaReportar.CONFIRMADO, EstadoDelReversoEnServidor.REVERSED, EstadoDelReporte.ENTREGADO)!!
        assertEquals(EstadoDelReporte.ENTREGADO, f.reporte)
        assertNull(l.aplicarAcuse(v.id(), ResultadoParaReportar.CONFIRMADO, EstadoDelReversoEnServidor.CONTRADICTION, EstadoDelReporte.ENTREGADO))
        assertEquals(EstadoDelIntento.NO_SE_COBRO, l.buscar(v.id())!!.estado)
        assertEquals(EstadoDelReversoEnServidor.REVERSED, l.buscar(v.id())!!.estadoEnServidor)
    }

    // ---- Arreglo r5: el registro `/fast` guarda su recibo en la fila (cambio C) ----

    /** El recibo y `REGISTRADO` van en UNA escritura: si la transacción truena, no queda ninguno de los dos. */
    @Test fun `marcarRegistrado guarda el recibo con REGISTRADO en una sola escritura`() {
        val l = libreta()
        val v = aprobada(l)
        val conFalla = reabrir(l, falla = "marcarRegistrado")
        falla { conFalla.marcarRegistrado(v.id(), "pago-1", "recibo-1") }
        val nada = conFalla.buscar(v.id())!!
        assertEquals(EstadoDelRegistro.PENDIENTE, nada.registro)
        assertNull(nada.registroRecibo)

        val sana = reabrir(conFalla)
        assertTrue(sana.marcarRegistrado(v.id(), "pago-1", "recibo-1"))
        val f = sana.buscar(v.id())!!
        assertEquals(EstadoDelRegistro.REGISTRADO, f.registro)
        assertEquals("pago-1", f.servidorPagoId)
        assertEquals("recibo-1", f.registroRecibo)
    }

    /**
     * Arreglo r6 (R6.7): partirla en dos transacciones también se ve. La copia se toma justo después del PRIMER commit que hace
     * `marcarRegistrado` (la muerte del proceso en ese instante) y, al reabrirla, estado, pago y recibo ya van juntos.
     */
    @Test fun `marcarRegistrado muerto tras su primer commit deja estado y recibo juntos`() {
        val copia = File(carpeta.root, "copia-registro.db")
        val db = LibretaDatabase.constructor(context, archivo).allowMainThreadQueries().build().also { abiertas += it }
        var armada = false
        var copiada = false
        val vivo = Libreta(db, { reloj }, { pared }, compuerta = { c, _ ->
            if (armada && !copiada && c == Compuerta.DESPUES_DEL_COMMIT) {
                copiada = true
                db.openHelper.writableDatabase.execSQL("VACUUM INTO ?", arrayOf(copia.path))
            }
        })
        val v = aprobada(vivo)
        armada = true
        assertTrue(vivo.marcarRegistrado(v.id(), "pago-1", "recibo-1"))
        assertTrue("hubo un commit", copiada)
        vivo.cerrar()

        archivo = copia
        val otro = libreta(proceso = UUID.randomUUID().toString())
        val f = otro.buscar(v.id())!!
        assertEquals(EstadoDelRegistro.REGISTRADO, f.registro)
        assertEquals("pago-1", f.servidorPagoId)
        assertEquals("recibo-1", f.registroRecibo)
        otro.cerrar()
    }

    /**
     * Cambio C: la evidencia del SERVIDOR registró la fila (mismo pago, sin recibo) antes de que el POST regresara: el recibo del POST
     * se guarda en ESA fila (sólo esa columna) y la respuesta sigue siendo false. Con otro pago, o si ya trae recibo, nada se escribe.
     */
    @Test fun `marcarRegistrado completa el recibo de la fila que ya registro la evidencia con el mismo pago`() {
        val l = libreta()
        val v = aprobada(l)
        assertTrue(l.guardarEvidenciaDelServidor(v.id(), "pago-1"))
        val registrada = l.buscar(v.id())!!
        assertEquals(EstadoDelRegistro.REGISTRADO, registrada.registro)

        assertFalse("ya estaba registrada", l.marcarRegistrado(v.id(), "pago-1", "recibo-1"))
        assertEquals("sólo el recibo cambia", registrada.copy(registroRecibo = "recibo-1"), l.buscar(v.id())!!.copy(actualizadoEnMs = registrada.actualizadoEnMs))
        assertFalse(l.marcarRegistrado(v.id(), "pago-1", "recibo-2"))
        assertEquals("el que ya estaba se queda", "recibo-1", l.buscar(v.id())!!.registroRecibo)

        val otra = aprobada(l)
        assertTrue(l.guardarEvidenciaDelServidor(otra.id(), "pago-otro"))
        val antes = l.buscar(otra.id())!!
        assertFalse(l.marcarRegistrado(otra.id(), "pago-2", "recibo-2"))
        assertFalse(l.marcarRegistrado(otra.id(), "pago-otro", null))
        assertEquals("otro pago, o sin recibo: no se toca", antes, l.buscar(otra.id()))
    }

    /** Arreglo r5: tomar y soltar sin cambio: la pausa es el arriendo (soltar no lo acorta), cada toma cuenta un intento, nada más se escribe. */
    @Test fun `tomarRegistro y soltarRegistro conservan la pausa y la cuenta`() {
        val l = libreta()
        val v = aprobada(l)
        assertTrue(l.tomarRegistro(v.id(), 1_000, 2_000))
        assertFalse("arriendo vigente: nadie más lo toma", l.tomarRegistro(v.id(), 1_500, 3_000))
        val tomada = l.buscar(v.id())!!
        assertTrue(l.soltarRegistro(v.id()))
        val suelta = l.buscar(v.id())!!
        assertEquals("soltar no cambia nada más que la hora", tomada, suelta.copy(actualizadoEnMs = tomada.actualizadoEnMs))
        assertEquals(1, suelta.registroIntentos)
        assertEquals("el arriendo no se acorta: es la pausa", 2_000L, suelta.registroArriendoHastaMs)
        assertEquals(EstadoDelRegistro.PENDIENTE, suelta.registro)
        assertNull(suelta.registroRecibo)

        assertFalse("sigue en su pausa", l.tomarRegistro(v.id(), 2_000, 9_000))
        assertTrue("vencida la pausa, otro intento", l.tomarRegistro(v.id(), 2_001, 9_000))
        assertEquals(2, l.buscar(v.id())!!.registroIntentos)
        assertTrue(l.marcarRegistrado(v.id(), "pago-1", "recibo-1"))
        assertFalse("registrada, ya no se suelta", l.soltarRegistro(v.id()))
        assertFalse("ni se toma", l.tomarRegistro(v.id(), 99_000, 100_000))
    }

    /**
     * hz:6e9bf65f:D8: el SERVIDOR registró el aprobado por su cuenta (el aviso de Blumon). Ya no obliga a nadie, pero falta el registro de la
     * terminal: sólo ella sabe la tarjeta, y sólo él trae el recibo. Va sin la pausa de los envíos que fallaron y se acaba con el recibo. Lo que
     * la terminal no oyó aprobar no se manda: no sabe si fue débito o crédito.
     */
    @Test fun `lo que registro el SERVIDOR todavia espera el registro de la terminal hasta tener su recibo`() {
        val l = libreta()
        val v = aprobada(l)
        fun porMandar(ahora: Long) = l.dao.candidatosAlRegistro(v.venueId, ahora)
        assertTrue(l.tomarRegistro(v.id(), 1_000, 900_000))
        assertTrue(l.guardarEvidenciaDelServidor(v.id(), "pago-1"))
        assertEquals("ya no obliga", 0, l.dao.contarSinTerminar())
        assertEquals("sin la pausa de antes", listOf(v.attemptId), porMandar(2_000))
        assertEquals("desde el primer envío", 0, l.buscar(v.id())!!.registroIntentos)

        assertTrue(l.tomarRegistro(v.id(), 2_000, 3_000))
        assertTrue(l.guardarEvidenciaDelServidor(v.id(), "pago-1"))
        assertFalse("el mismo aviso otra vez no le quita su pausa", l.tomarRegistro(v.id(), 2_500, 9_000))
        assertEquals(emptyList<String>(), porMandar(2_500))
        assertTrue("vencida la pausa, otra vez", l.tomarRegistro(v.id(), 3_001, 9_000))
        l.marcarRegistrado(v.id(), "pago-1", "recibo-1")
        assertEquals("recibo-1", l.buscar(v.id())!!.registroRecibo)
        assertFalse("con su recibo ya terminó", l.tomarRegistro(v.id(), 99_000, 100_000))

        val sinOir = enviada(l)
        l.transicionar(sinOir.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) }
        assertTrue(l.guardarEvidenciaDelServidor(sinOir.id(), "pago-2"))
        assertFalse(l.tomarRegistro(sinOir.id(), 99_000, 100_000))
        assertEquals(emptyList<String>(), porMandar(99_000))
    }

    // ---- el arranque después de un apagón ----

    @Test fun `recuperar no reusa contador y deja por confirmar`() {
        var l = libreta()
        val c = l.reservarContador(ksn, 100)!!
        val anotada = venta()
        assertTrue(l.anotar(anotada))
        val v = venta()
        assertTrue(l.anotar(v))
        assertTrue(l.marcarEnviado(v.id(), reloj, datos(contador = c)))
        val comprometida = enviada(l)
        assertEquals(Arbitraje.Comprometido, l.comprometerAReversar(comprometida.id()))

        l = reabrir(l, proceso = UUID.randomUUID().toString()) // el proceso murió; arranca otro
        assertEquals(setOf(anotada.attemptId, v.attemptId, comprometida.attemptId), l.recuperarAlArrancar { emptyList() }.map { it.valor }.toSet())
        assertEquals(EstadoDelIntento.NO_SALIO, l.buscar(anotada.id())!!.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, l.buscar(anotada.id())!!.motivoNoSalio)
        assertEquals(EstadoDelIntento.NO_SE, l.buscar(v.id())!!.estado)
        val sinPost = l.buscar(comprometida.id())!!
        assertEquals(EstadoDelIntento.NO_SE, sinPost.estado)
        assertEquals(EstadoDelReverso.NO_CONCLUYENTE, sinPost.reverso)
        assertFalse(sinPost.pudoEntrar)
        assertEquals(EstadoDelReporte.NO_APLICA, sinPost.reporte)
        assertTrue(l.reservarContador(ksn, 100)!! > c)
        assertTrue(l.recuperarAlArrancar { emptyList() }.isEmpty()) // idempotente
        assertFalse(l.reclamarReverso(comprometida.id())) // de un proceso muerto ya no se reversa
    }

    @Test fun `recuperar un RECLAMADO deja pudoEntrar`() {
        var l = libreta()
        val v = reclamada(l)
        l = reabrir(l, proceso = UUID.randomUUID().toString())
        assertEquals(listOf(v.attemptId), l.recuperarAlArrancar { emptyList() }.map { it.valor })
        val f = l.buscar(v.id())!!
        assertTrue(f.pudoEntrar)
        assertEquals(EstadoDelReverso.NO_CONCLUYENTE, f.reverso)
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
    }

    @Test fun `recuperar un RECLAMADO encola PUDO_ENTRAR en la misma transaccion`() {
        var l = libreta()
        val horaDelReclamo = pared
        val v = reclamada(l)
        pared = pared.plusSeconds(600)
        val otro = UUID.randomUUID().toString()
        l = reabrir(l, proceso = otro, falla = "recuperarAlArrancar")
        falla { l.recuperarAlArrancar { emptyList() } }
        l = reabrir(l, proceso = otro)
        val antes = l.buscar(v.id())!!
        assertFalse(antes.pudoEntrar)
        assertEquals(EstadoDelReporte.NO_APLICA, antes.reporte)
        assertEquals(EstadoDelReverso.RECLAMADO, antes.reverso)

        l.recuperarAlArrancar { emptyList() }
        l = reabrir(l, proceso = otro)
        val f = l.buscar(v.id())!!
        assertTrue(f.pudoEntrar)
        assertEquals(EstadoDelReporte.PENDIENTE, f.reporte)
        assertEquals(ResultadoParaReportar.PUDO_ENTRAR, f.resultadoParaReportar)
        assertEquals(horaDelReclamo.toString(), f.horaObservadaIso)
        assertEquals(listOf(v.attemptId), l.pendientesDeReporte().map { it.attemptId })
    }

    @Test fun `recuperar no toca un reporte ya encolado ni un reverso confirmado`() {
        var l = libreta()
        val entregada = reclamada(l)
        assertTrue(l.cerrarVuelta(entregada.id(), ClaseDelReverso.Reintentar("68", false, pared), ResultadoParaReportar.PUDO_ENTRAR, EstadoDelIntento.NO_SE, salio = false))
        assertTrue(l.aplicarAcuse(entregada.id(), ResultadoParaReportar.PUDO_ENTRAR, EstadoDelReversoEnServidor.REVERSING, EstadoDelReporte.ENTREGADO) != null)
        val confirmada = reclamada(l)
        assertTrue(l.cerrarVuelta(confirmada.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio = true))
        l = reabrir(l, proceso = UUID.randomUUID().toString())
        assertTrue(l.recuperarAlArrancar { emptyList() }.isEmpty())
        assertEquals(EstadoDelReporte.ENTREGADO, l.buscar(entregada.id())!!.reporte)
        assertEquals(EstadoDelReverso.CONFIRMADO, l.buscar(confirmada.id())!!.reverso)
    }

    // ---- la cancelación ----

    @Test fun `anotar cancelacion exige mismo ambito`() {
        val l = libreta()
        val original = aprobada(l)
        val ambito = original.ambito()
        assertEquals(ResultadoDeAnotarCancelacion.OtroAmbito, l.anotarCancelacion(cancelacionDe(original, posId = "2002"), "2002|9000000001|SANDBOX"))
        assertEquals(ResultadoDeAnotarCancelacion.OtroAmbito, l.anotarCancelacion(cancelacionDe(original, venue = "venue-2"), ambito))
        assertEquals(ResultadoDeAnotarCancelacion.OtroAmbito, l.anotarCancelacion(cancelacionDe(original), "2002|9000000001|SANDBOX"))
        assertEquals(ResultadoDeAnotarCancelacion.SinVentaAprobada, l.anotarCancelacion(cancelacionDe(enviada(l)), ambito))
        val otraCancelacion = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(otraCancelacion, ambito))
        assertEquals(
            ResultadoDeAnotarCancelacion.SinVentaAprobada,
            l.anotarCancelacion(venta().copy(operacion = Operacion.CANCELACION, operacionOriginal = otraCancelacion.attemptId), ambito),
        )
    }

    /** T9 regla N: una cancelación que no se admite deja SU fila `NO_SALIO` con su motivo, en la misma transacción. */
    @Test fun `anotar cancelacion que no se admite deja su fila NO_SALIO con su motivo`() {
        val l = libreta()
        val original = aprobada(l)
        val ambito = original.ambito()
        val sinOriginal = cancelacionDe(original).copy(operacionOriginal = AttemptId.nuevo().valor, importeCentavos = 0)
        val enDuda = cancelacionDe(enviada(l))
        val deOtroVenue = cancelacionDe(original, venue = "venue-2").copy(importeCentavos = 0)
        val primera = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.SinVentaAprobada, l.anotarCancelacion(sinOriginal, ambito))
        assertEquals(ResultadoDeAnotarCancelacion.SinVentaAprobada, l.anotarCancelacion(enDuda, ambito))
        assertEquals(ResultadoDeAnotarCancelacion.OtroAmbito, l.anotarCancelacion(deOtroVenue, ambito))
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(primera, ambito))
        val segunda = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.YaExiste, l.anotarCancelacion(segunda, ambito))
        for ((c, motivo) in listOf(
            sinOriginal to MotivoNoSalio.SIN_VENTA_APROBADA, enDuda to MotivoNoSalio.SIN_VENTA_APROBADA,
            deOtroVenue to MotivoNoSalio.OTRO_AMBITO, segunda to MotivoNoSalio.CANCELACION_YA_EXISTE,
        )) {
            val f = l.buscar(c.id())!!
            assertEquals(motivo.name, EstadoDelIntento.NO_SALIO, f.estado)
            assertEquals(motivo, f.motivoNoSalio)
            assertEquals(Operacion.CANCELACION, f.operacion)
        }
        assertEquals("sin original no se sabe el importe", 0L, l.buscar(sinOriginal.id())!!.importeCentavos)
        // R14-5: a otro venue no se le copia el importe de la original.
        assertEquals(0L, l.buscar(deOtroVenue.id())!!.importeCentavos)
        // Un folio de un solo uso: el mismo id ya no se anota, ni aunque ahora sí se pudiera.
        l.transicionar(primera.id(), EstadoDelIntento.ANOTADO) { it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.OTRA_TARJETA) }
        assertEquals(ResultadoDeAnotarCancelacion.FolioUsado, l.anotarCancelacion(segunda, ambito))
        assertEquals(MotivoNoSalio.CANCELACION_YA_EXISTE, l.buscar(segunda.id())!!.motivoNoSalio)
        // Las NO_SALIO no vetan a una cancelación nueva de la misma original.
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(cancelacionDe(original), ambito))
    }

    /** Hito 3: el banco aprobó, la terminal no lo oyó y el SERVIDOR registró la venta por el aviso de Blumon, que trae su número de operación. */
    @Test fun `la venta que registro el SERVIDOR se cancela con el numero de operacion de Avoqado`() {
        val l = libreta()
        val v = enviada(l)
        l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) }
        fun anotar(operacion: Long?) = cancelacionDe(v).let { it to l.anotarCancelacion(it, v.ambito(), operacion) }

        assertEquals("en duda y nadie dice que se cobró", ResultadoDeAnotarCancelacion.SinVentaAprobada, anotar(4_321).second)
        assertTrue(l.guardarEvidenciaDelServidor(v.id(), null))
        assertEquals("se cobró, pero todavía no hay pago", ResultadoDeAnotarCancelacion.SinVentaAprobada, anotar(4_321).second)
        assertTrue(l.guardarEvidenciaDelServidor(v.id(), "pago-1"))
        assertEquals("sin su número de operación", ResultadoDeAnotarCancelacion.SinVentaAprobada, anotar(null).second)
        assertNull("nada de eso toca la venta", l.buscar(v.id())!!.operationNumber)

        val (c, r) = anotar(4_321)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, r)
        val venta = l.buscar(v.id())!!
        assertEquals(4_321L, venta.operationNumber)
        assertEquals("sigue sin afirmar lo que no oyó", EstadoDelIntento.NO_SE, venta.estado)
        assertEquals(v.importeCentavos, l.buscar(c.id())!!.importeCentavos)
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(c.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        assertEquals("una sola a la vez", ResultadoDeAnotarCancelacion.YaExiste, anotar(4_321).second)
    }

    /** El número que dio el banco manda: el de Avoqado sólo llena el que falta, y sólo si la cancelación se admite. */
    @Test fun `el numero de operacion de Avoqado no pisa el del banco ni se escribe en otra sucursal`() {
        val l = libreta()
        val oida = aprobada(l)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(cancelacionDe(oida), oida.ambito(), 4_321))
        assertEquals(1_234_567L, l.buscar(oida.id())!!.operationNumber)

        val v = enviada(l)
        l.transicionar(v.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) }
        assertTrue(l.guardarEvidenciaDelServidor(v.id(), "pago-1"))
        assertEquals(ResultadoDeAnotarCancelacion.OtroAmbito, l.anotarCancelacion(cancelacionDe(v, venue = "venue-2"), v.ambito(), 4_321))
        assertNull(l.buscar(v.id())!!.operationNumber)
    }

    /** Con el reverso confirmado el dinero ya regresó: aunque el SERVIDOR haya registrado la venta, no se devuelve otra vez. */
    @Test fun `la venta que registro el SERVIDOR no se cancela si su reverso se confirmo`() {
        val l = libreta()
        val v = reclamada(l)
        assertTrue(l.guardarEvidenciaDelServidor(v.id(), "pago-1"))
        assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio = true))
        assertEquals(ResultadoDeAnotarCancelacion.SinVentaAprobada, l.anotarCancelacion(cancelacionDe(v), v.ambito(), 4_321))
        assertNull(l.buscar(v.id())!!.operationNumber)
    }

    /** T9: la fila de la cancelación toma el importe, el origen y `vinculado` de la original (quien llama no los sabe). */
    @Test fun `anotar cancelacion toma el importe de la original`() {
        val l = libreta()
        val original = aprobada(l, venta(origen = Origen.LOCAL_SIN_SOLICITUD))
        val c = cancelacionDe(original).copy(importeCentavos = 0)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(c, original.ambito()))
        val f = l.buscar(c.id())!!
        assertEquals(original.importeCentavos, f.importeCentavos)
        assertEquals(Origen.LOCAL_SIN_SOLICITUD, f.origen)
        assertFalse(f.vinculado)
    }

    /** T9 regla C: el veto de una cancelación sin fila inserta SU fila `NO_SALIO(INTERRUMPIDO)`; un `anotarCancelacion` después pierde. */
    @Test fun `vetar por corte una cancelacion sin fila`() {
        val l = libreta()
        val original = aprobada(l)
        val c = cancelacionDe(original).copy(importeCentavos = 0)
        assertTrue(l.vetarPorCorte(c))
        val f = l.buscar(c.id())!!
        assertEquals(EstadoDelIntento.NO_SALIO, f.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, f.motivoNoSalio)
        assertTrue(f.cortarAntesDeSalir)
        assertEquals(ResultadoDeAnotarCancelacion.FolioUsado, l.anotarCancelacion(c, original.ambito()))
        // Una VENTA sigue sin poder guardarse con importe 0.
        assertTrue(runCatching { l.vetarPorCorte(venta().copy(importeCentavos = 0)) }.exceptionOrNull() is IllegalArgumentException)
    }

    /** r1 C: `marcarCancelacionEnviada` dice POR QUÉ no sale: la propia fila, la original o otra cancelación viva. */
    @Test fun `marcar cancelacion enviada distingue la causa`() {
        val l = libreta()
        val original = aprobada(l)
        val c = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(c, original.ambito()))
        val d = datos(huellaLectura = "c".repeat(64))
        l.transicionar(original.id(), EstadoDelIntento.APROBADO) { it.copy(estado = EstadoDelIntento.NO_SE) }
        assertEquals(ResultadoDeEnviarCancelacion.SinVentaAprobada, l.marcarCancelacionEnviada(c.id(), reloj, d))
        assertEquals(ResultadoDeEnviarCancelacion.YaNoAplica, l.marcarCancelacionEnviada(AttemptId.nuevo(), reloj, d))
        assertTrue(l.vetarPorCorte(l.buscar(c.id())!!))
        assertEquals(ResultadoDeEnviarCancelacion.YaNoAplica, l.marcarCancelacionEnviada(c.id(), reloj, d))
    }

    /** r1 D: una cancelación huérfana se cierra como duda, sin tocar reverso ni reporte (una cancelación nunca se reversa). */
    @Test fun `cerrar huerfana de una cancelacion`() {
        val l = libreta()
        val original = aprobada(l)
        val enviada = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(enviada, original.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(enviada.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        val f = l.cerrarHuerfana(enviada.id())!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
        assertEquals("hito 3 (D-8): la duda le avisa al SERVIDOR", EstadoDelReporte.PENDIENTE, f.reporte)
        assertFalse(f.pudoEntrar)
        l.transicionar(enviada.id(), EstadoDelIntento.NO_SE) { it.copy(estado = EstadoDelIntento.RECHAZADO, codigo = "51") }
        val anotada = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(anotada, original.ambito()))
        val g = l.cerrarHuerfana(anotada.id())!!
        assertEquals(EstadoDelIntento.NO_SALIO, g.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, g.motivoNoSalio)
    }

    /** Ronda 2 · S (R15-2): una lectura ya enviada no sale en NINGUNA cancelación, tampoco en la de otra venta. */
    @Test fun `una lectura ya enviada no sale en la cancelacion de otra venta`() {
        val l = libreta()
        val primera = aprobada(l)
        val segunda = aprobada(l)
        val a = cancelacionDe(primera)
        val b = cancelacionDe(segunda)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(a, primera.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(a.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(b, segunda.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.LecturaRepetida, l.marcarCancelacionEnviada(b.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(b.id(), reloj, datos(huellaLectura = "d".repeat(64))))
    }

    @Test fun `anotar cancelacion veta segunda en duda`() {
        val l = libreta()
        val original = aprobada(l)
        val primera = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(primera, original.ambito()))
        assertEquals(ResultadoDeAnotarCancelacion.YaExiste, l.anotarCancelacion(cancelacionDe(original), original.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(primera.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        l.transicionar(primera.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) }
        assertEquals(ResultadoDeAnotarCancelacion.YaExiste, l.anotarCancelacion(cancelacionDe(original), original.ambito()))
        l.transicionar(primera.id(), EstadoDelIntento.NO_SE) { it.copy(estado = EstadoDelIntento.RECHAZADO, codigo = "TX_024") }
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(cancelacionDe(original), original.ambito()))
    }

    @Test fun `anotar cancelacion veta lectura repetida`() {
        val l = libreta()
        val original = aprobada(l)
        val primera = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(primera, original.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(primera.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        assertTrue(l.guardarRechazo(primera.id(), "TX_024", "No se pudo cancelar") is Arbitraje.Vigente)
        val segunda = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(segunda, original.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.LecturaRepetida, l.marcarCancelacionEnviada(segunda.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        assertEquals(EstadoDelIntento.ANOTADO, l.buscar(segunda.id())!!.estado)
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(segunda.id(), reloj, datos(huellaLectura = "d".repeat(64))))
    }

    @Test fun `marcar cancelacion enviada rechaza lectura igual a la de la venta`() {
        val l = libreta()
        val original = aprobada(l, lectura = lecturaDeLaVenta)
        val c = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(c, original.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.LecturaRepetida, l.marcarCancelacionEnviada(c.id(), reloj, datos(huellaLectura = lecturaDeLaVenta)))
        assertEquals(ResultadoDeEnviarCancelacion.OtraTarjeta, l.marcarCancelacionEnviada(c.id(), reloj, datos(huellaTarjeta = "e".repeat(64), huellaLectura = "c".repeat(64))))
        assertFalse(l.marcarEnviado(c.id(), reloj, datos(huellaLectura = lecturaDeLaVenta))) // una cancelación no se salta las revisiones, ni con una lectura repetida
        assertEquals(EstadoDelIntento.ANOTADO, l.buscar(c.id())!!.estado)
        assertTrue(l.vetarPorCorte(c))
        assertEquals(ResultadoDeEnviarCancelacion.YaNoAplica, l.marcarCancelacionEnviada(c.id(), reloj, datos(huellaLectura = "c".repeat(64))))
    }

    /** Bloque 1b · fila 11 (R15-2): una lectura que ya salió en OTRA fila (venta o cancelación), o sin huella, no sale en una VENTA. */
    @Test fun `marcarEnviado de una venta con la lectura de otra fila no sale`() {
        val l = libreta()
        val primera = aprobada(l, lectura = lecturaDeLaVenta)
        val c = cancelacionDe(primera)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(c, primera.ambito()))
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(c.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        val laPrimera = l.buscar(primera.id())
        val laCancelacion = l.buscar(c.id())
        for (repetida in listOf<String?>(lecturaDeLaVenta, "c".repeat(64), null)) {
            val v = venta()
            assertTrue(l.anotar(v))
            assertFalse("$repetida", l.marcarEnviado(v.id(), reloj, datos().copy(huellaLectura = repetida)))
            val f = l.buscar(v.id())!!
            assertEquals("$repetida", EstadoDelIntento.NO_SALIO, f.estado)
            assertEquals("$repetida", MotivoNoSalio.LECTURA_REPETIDA, f.motivoNoSalio)
            assertNull("$repetida", f.huellaLectura)
            assertNull("$repetida", f.enviadoEnMs)
            assertFalse("$repetida: el folio es de un solo uso", l.marcarEnviado(v.id(), reloj, datos(huellaLectura = "e".repeat(64))))
        }
        assertEquals("la otra venta no cambia", laPrimera, l.buscar(primera.id()))
        assertEquals("la cancelación no cambia", laCancelacion, l.buscar(c.id()))
        // La misma tarjeta con una lectura NUEVA sí sale.
        val nueva = venta()
        assertTrue(l.anotar(nueva))
        assertTrue(l.marcarEnviado(nueva.id(), reloj, datos(huellaLectura = "d".repeat(64))))
        assertEquals(EstadoDelIntento.ENVIADO, l.buscar(nueva.id())!!.estado)
    }

    /** Mete la fila directo en la tabla, sin las revisiones de la libreta: el CAS de envío tiene que volver a revisar. */
    private fun insertarDirecto(l: Libreta, i: IntentoEntity) {
        assertTrue(l.dao.insertar(i.copy(procesoId = Libreta.PROCESO_ID)) != -1L)
    }

    @Test fun `anotar no acepta una cancelacion`() {
        val l = libreta()
        val c = cancelacionDe(aprobada(l))
        assertTrue(runCatching { l.anotar(c) }.exceptionOrNull() is IllegalArgumentException)
        assertNull(l.buscar(c.id()))
    }

    @Test fun `dos cancelaciones anotadas directo la segunda no sale`() {
        val l = libreta()
        val original = aprobada(l)
        val primera = cancelacionDe(original)
        val segunda = cancelacionDe(original)
        insertarDirecto(l, primera)
        insertarDirecto(l, segunda)
        val c = datos(huellaLectura = "c".repeat(64))
        val d = datos(huellaLectura = "d".repeat(64))
        // Dos vivas a la vez: ninguna sale.
        assertEquals(ResultadoDeEnviarCancelacion.YaExiste, l.marcarCancelacionEnviada(primera.id(), reloj, c))
        assertEquals(ResultadoDeEnviarCancelacion.YaExiste, l.marcarCancelacionEnviada(segunda.id(), reloj, d))
        l.transicionar(segunda.id(), EstadoDelIntento.ANOTADO) { it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.CANCELACION_YA_EXISTE) }
        assertEquals(ResultadoDeEnviarCancelacion.Enviada, l.marcarCancelacionEnviada(primera.id(), reloj, c))
        // Con una ENVIADA y luego CANCELADA, otra anotada directo tampoco sale.
        val tercera = cancelacionDe(original)
        insertarDirecto(l, tercera)
        assertEquals(ResultadoDeEnviarCancelacion.YaExiste, l.marcarCancelacionEnviada(tercera.id(), reloj, d))
        l.transicionar(primera.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.CANCELADA) }
        assertEquals(ResultadoDeEnviarCancelacion.YaExiste, l.marcarCancelacionEnviada(tercera.id(), reloj, d))
        assertEquals(EstadoDelIntento.ANOTADO, l.buscar(tercera.id())!!.estado)
    }

    @Test fun `marcar cancelacion enviada rechaza otro venue`() {
        val l = libreta()
        val original = aprobada(l)
        val deOtroVenue = cancelacionDe(original, venue = "venue-2")
        insertarDirecto(l, deOtroVenue)
        assertEquals(ResultadoDeEnviarCancelacion.OtroAmbito, l.marcarCancelacionEnviada(deOtroVenue.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        assertEquals(EstadoDelIntento.ANOTADO, l.buscar(deOtroVenue.id())!!.estado)
        // El motor la cierra; si no, como cancelación viva vetaría a la siguiente.
        l.transicionar(deOtroVenue.id(), EstadoDelIntento.ANOTADO) { it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.OTRO_AMBITO) }
        val deOtraCaja = cancelacionDe(original, posId = "2002")
        insertarDirecto(l, deOtraCaja)
        assertEquals(ResultadoDeEnviarCancelacion.OtroAmbito, l.marcarCancelacionEnviada(deOtraCaja.id(), reloj, datos(huellaLectura = "c".repeat(64))))
        assertEquals(EstadoDelIntento.ANOTADO, l.buscar(deOtraCaja.id())!!.estado)
    }

    // ---- I3: la fila ilegible (fase 3, bloque 1) ----

    /** I3: una fila ilegible se salta y NO se toca; las demás se cierran como siempre. Nunca se traduce a un desenlace. */
    @Test fun `una fila ilegible no detiene la recuperacion de las demas`() {
        var l = libreta()
        val enumRaro = enviada(l)
        val idViejo = enviada(l)
        val buena = enviada(l)
        val sql = l.db.openHelper.writableDatabase
        sql.execSQL("UPDATE intentos SET marca = 'DISCOVER' WHERE attemptId = ?", arrayOf(enumRaro.attemptId))
        sql.execSQL("UPDATE intentos SET attemptId = ? WHERE attemptId = ?", arrayOf(ID_DE_36, idViejo.attemptId))
        l = reabrir(l, proceso = UUID.randomUUID().toString())
        assertEquals(listOf(buena.attemptId), l.recuperarAlArrancar { emptyList() }.map { it.valor })
        assertEquals(EstadoDelIntento.NO_SE, l.buscar(buena.id())!!.estado)
        for (id in listOf(enumRaro.attemptId, ID_DE_36)) {
            l.db.openHelper.readableDatabase.query("SELECT estado FROM intentos WHERE attemptId = ?", arrayOf(id)).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("la ilegible no se toca", "ENVIADO", c.getString(0))
            }
        }
    }

    /** Codex r3 #3 (vara 2): el punto único. Una fila que Room lee pero que no pasa la validación ni se entrega ni se escribe. */
    @Test fun `una fila que no pasa la validacion no se lee ni se escribe`() {
        val l = libreta()
        val v = aprobada(l)
        l.db.openHelper.writableDatabase.execSQL(
            "UPDATE intentos SET operationNumber = 99999999999 WHERE attemptId = ?", arrayOf(v.attemptId), // fuera de 1..9_999_999_999
        )
        val antes = cruda(l, v.attemptId)
        reloj += 1 // una escritura cambiaría `actualizadoEnMs`
        assertThrows(FilaIlegible::class.java) { l.buscar(v.id()) }
        assertThrows(FilaIlegible::class.java) { l.transicionar(v.id(), EstadoDelIntento.APROBADO) { it.copy(estado = EstadoDelIntento.NO_SE) } }
        assertThrows(FilaIlegible::class.java) { l.vetarPorCorte(v) }
        assertEquals("la fila ilegible no se toca", antes, cruda(l, v.attemptId))
    }

    /** La fila tal como está en la tabla, columna por columna, sin pasar por Room ni por la validación. */
    private fun cruda(l: Libreta, id: String): List<String?> =
        l.db.openHelper.readableDatabase.query("SELECT * FROM intentos WHERE attemptId = ?", arrayOf(id)).use { c ->
            assertTrue(c.moveToFirst())
            (0 until c.columnCount).map { c.getString(it) }
        }

    /** I3: una cancelación HERMANA que Room lee pero no pasa la validación hace tronar las dos revisiones que las recorren. */
    @Test fun `una cancelacion hermana que no pasa la validacion hace tronar anotar y enviar la cancelacion`() {
        val l = libreta()
        val original = aprobada(l)
        val c = cancelacionDe(original)
        assertEquals(ResultadoDeAnotarCancelacion.Anotada, l.anotarCancelacion(c, original.ambito()))
        // Sin la validación, esta hermana cerrada no vetaría nada y `c` saldría al banco.
        insertarDirecto(
            l,
            cancelacionDe(original).copy(attemptId = ID_DE_36, estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.OTRA_TARJETA),
        )
        val antes = cruda(l, c.attemptId)
        reloj += 1
        assertThrows(FilaIlegible::class.java) { l.marcarCancelacionEnviada(c.id(), reloj, datos(huellaLectura = "c".repeat(64))) }
        val otra = cancelacionDe(original)
        assertThrows(FilaIlegible::class.java) { l.anotarCancelacion(otra, original.ambito()) }
        assertEquals(antes, cruda(l, c.attemptId))
        l.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM intentos WHERE attemptId = ?", arrayOf(otra.attemptId)).use {
            assertTrue(it.moveToFirst())
            assertEquals("la transacción que tronó no deja fila", 0, it.getInt(0))
        }
    }

    @Test fun `la salud cuenta avisos pendientes, el mas viejo, los sin hora y las filas ilegibles`() {
        val l = libreta()
        assertEquals(SaludDeLaLibreta(0, null, 0, 0), l.salud())
        val viejo = pared
        // C4 (Codex b1 r1): el aviso más viejo NO se inserta primero (las filas se recorren por rowid).
        val nuevo = viejo.plusSeconds(60)
        val b = reclamada(l)
        assertTrue(l.cerrarVuelta(b.id(), ClaseDelReverso.Confirmado(nuevo), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE, salio = false))
        val a = reclamada(l)
        assertTrue(l.cerrarVuelta(a.id(), ClaseDelReverso.Confirmado(viejo), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE, salio = false))
        val c = reclamada(l)
        assertTrue(l.cerrarVuelta(c.id(), ClaseDelReverso.Confirmado(nuevo), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE, salio = false))
        val sql = l.db.openHelper.writableDatabase
        sql.execSQL("UPDATE intentos SET horaObservadaIso = NULL WHERE attemptId = ?", arrayOf(c.attemptId))
        // C4: una hora que no se puede leer cuenta como «sin hora», sin tronar.
        val d = reclamada(l)
        assertTrue(l.cerrarVuelta(d.id(), ClaseDelReverso.Confirmado(nuevo), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE, salio = false))
        sql.execSQL("UPDATE intentos SET horaObservadaIso = 'no es una hora' WHERE attemptId = ?", arrayOf(d.attemptId))
        // C4: una fila legible abierta (ENVIADO) SIN aviso pendiente no es un aviso.
        enviada(l)
        // Las tres ilegibles: enum desconocido, id de 36, y un reverso abierto (RECLAMADO) de una fila NO_SE con valor desconocido.
        val enumRaro = enviada(l)
        sql.execSQL("UPDATE intentos SET marca = 'DISCOVER' WHERE attemptId = ?", arrayOf(enumRaro.attemptId))
        val idViejo = enviada(l)
        sql.execSQL("UPDATE intentos SET attemptId = ? WHERE attemptId = ?", arrayOf(ID_DE_36, idViejo.attemptId))
        val reversoRaro = reclamada(l)
        assertNotNull(l.transicionar(reversoRaro.id(), EstadoDelIntento.ENVIADO) { it.copy(estado = EstadoDelIntento.NO_SE) })
        sql.execSQL("UPDATE intentos SET reverso = 'DESCONOCIDO' WHERE attemptId = ?", arrayOf(reversoRaro.attemptId))
        assertEquals(
            SaludDeLaLibreta(reportesPendientes = 4, reportePendienteMasViejo = viejo, reportesSinHora = 2, filasIlegibles = 3),
            l.salud(),
        )
    }

    /**
     * m1 (revisión final): el listado de avisos es sólo de ids y cada fila se lee después, aparte. Un aviso que alguien cierra
     * entre el listado y su lectura (aquí, justo antes de leer su fila) ya no se entrega.
     */
    @Test fun `un aviso que se cierra entre el listado y su lectura no se entrega`() {
        var cerrarAntesDeLeer: String? = null
        lateinit var base: LibretaDatabase
        base = LibretaDatabase.constructor(context, archivo).allowMainThreadQueries()
            .setQueryCallback({ sql, _ ->
                val id = cerrarAntesDeLeer
                if (id != null && "WHERE rowid" in sql) {
                    cerrarAntesDeLeer = null
                    base.openHelper.writableDatabase.execSQL("UPDATE intentos SET reporte = 'ENTREGADO' WHERE attemptId = ?", arrayOf(id))
                }
            }, Runnable::run)
            .build().also { abiertas += it }
        val l = Libreta(base, { reloj }, { pared })
        val a = reclamada(l)
        assertTrue(l.cerrarVuelta(a.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE, salio = false))
        val b = reclamada(l)
        assertTrue(l.cerrarVuelta(b.id(), ClaseDelReverso.Confirmado(pared), ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE, salio = false))
        assertEquals(listOf(a.attemptId, b.attemptId), l.pendientesDeReporte().map { it.attemptId })
        cerrarAntesDeLeer = a.attemptId
        assertEquals(listOf(b.attemptId), l.pendientesDeReporte().map { it.attemptId })
        assertEquals("el aviso sí se cerró", EstadoDelReporte.ENTREGADO, l.buscar(a.id())!!.reporte)
    }

    /** Codex r4 #3: Room pone el valor crudo en su mensaje; el lector lanza un error de mensaje fijo, sin la excepción original. */
    @Test fun `el error de una fila ilegible no trae el valor danado`() {
        val l = libreta()
        val v = enviada(l)
        l.db.openHelper.writableDatabase.execSQL("UPDATE intentos SET marca = 'VALORDANADO' WHERE attemptId = ?", arrayOf(v.attemptId))
        val e = assertThrows(FilaIlegible::class.java) { l.buscar(v.id()) }
        assertEquals("fila ilegible", e.message)
        assertNull(e.cause)
        assertFalse(e.toString(), "VALORDANADO" in e.toString())
    }

    // ---- Task 9: lo leído se guarda reintentando el guardado (corrección #16, TX_008, cerrarSinVuelta) ----

    /** Task 9 (#16): lo que Room leyó y no puede convertir sigue siendo una fila ilegible (permanente), también dentro de una escritura. */
    @Test fun `una fila con un enum desconocido sigue siendo FilaIlegible`() {
        val l = libreta()
        val v = enviada(l)
        l.db.openHelper.writableDatabase.execSQL("UPDATE intentos SET marca = 'DISCOVER' WHERE attemptId = ?", arrayOf(v.attemptId))
        assertThrows(FilaIlegible::class.java) { l.buscar(v.id()) }
        assertThrows(FilaIlegible::class.java) { l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3") }
    }

    /**
     * Task 9 (#16): SQLite que no contesta (base ocupada, E/S) al leer no dice nada de la fila: `FallaPasajera`, de mensaje fijo
     * y sin la causa, con la clase de la excepción. Vale para la fila y para las cancelaciones; al volver la base, la fila sigue
     * intacta.
     */
    @Test fun `una SQLiteException al leer es FallaPasajera`() {
        var buscarOcupada = false
        var cancelacionesOcupadas = false
        val db = LibretaDatabase.constructor(context, archivo).allowMainThreadQueries().build().also { abiertas += it }
        val dao = object : LibretaDao by db.dao() {
            override fun buscar(id: String): IntentoEntity? =
                if (buscarOcupada) throw SQLiteDatabaseLockedException("database is locked: $id") else db.dao().buscar(id)

            override fun cancelacionesDe(original: String): List<IntentoEntity> =
                if (cancelacionesOcupadas) throw SQLiteDiskIOException("disk I/O error: $original") else db.dao().cancelacionesDe(original)
        }
        val l = Libreta(db = db, dao = dao, ahora = { reloj }, relojDePared = { pared })
        val v = enviada(l)
        buscarOcupada = true
        val e = assertThrows(FallaPasajera::class.java) { l.buscar(v.id()) }
        assertEquals("SQLiteDatabaseLockedException", e.clase)
        assertEquals("falla pasajera de la base", e.message)
        assertNull(e.cause)
        assertFalse(e.toString(), v.attemptId in e.toString())
        assertThrows(FallaPasajera::class.java) { l.guardarAprobacion(v.id(), 1_234_567, "A1B2C3") }
        buscarOcupada = false
        assertEquals("la escritura no tocó la fila", EstadoDelIntento.ENVIADO, l.buscar(v.id())!!.estado)

        val original = aprobada(l)
        cancelacionesOcupadas = true
        val c = assertThrows(FallaPasajera::class.java) { l.anotarCancelacion(cancelacionDe(original), original.ambito()) }
        assertEquals("SQLiteDiskIOException", c.clase)
    }

    /**
     * Task 9 (revisión de la Task 8, duda 2): tras un `TX_008` temprano la huérfana reporta lo mismo que `alPlazo` (`RECHAZADO` con
     * su código): §3, `NO_SE` con el reverso salido lleva reporte. Dos ventas iguales: una la cierra `alPlazo` en vivo; la otra se
     * queda en `NO_CONCLUYENTE` porque el proceso muere antes, y la recupera otro.
     */
    @Test fun `la huerfana tras un TX_008 temprano reporta como alPlazo`() {
        var l = libreta()
        val enVivo = reclamada(l)
        val muerta = reclamada(l)
        for (v in listOf(enVivo, muerta)) {
            assertTrue(l.cerrarVuelta(v.id(), ClaseDelReverso.Reintentar("TX_008", true, pared), null, null, salio = true))
        }
        // Lo que hace `alPlazo` con NO_CONCLUYENTE + TX_008 y sin pudoEntrar.
        assertTrue(l.cerrarVuelta(enVivo.id(), ClaseDelReverso.NoEnviado, ResultadoParaReportar.RECHAZADO, EstadoDelIntento.NO_SE, salio = false))
        l = reabrir(l, proceso = UUID.randomUUID().toString())
        assertEquals(listOf(muerta.attemptId), l.recuperarAlArrancar { emptyList() }.map { it.valor })

        val porPlazo = l.buscar(enVivo.id())!!
        val huerfana = l.buscar(muerta.id())!!
        assertEquals(EstadoDelReporte.PENDIENTE, huerfana.reporte)
        assertEquals(ResultadoParaReportar.RECHAZADO, huerfana.resultadoParaReportar)
        assertEquals("TX_008", huerfana.codigoParaReportar)
        val campos = listOf<(IntentoEntity) -> Any?>(
            { it.estado }, { it.reverso }, { it.pudoEntrar }, { it.reversoSalio }, { it.reporte }, { it.resultadoParaReportar },
            { it.codigoParaReportar }, { it.horaObservadaIso },
        )
        assertEquals(campos.map { it(porPlazo) }, campos.map { it(huerfana) })
    }

    /**
     * Task 9 (§8.2, duda 3 de la revisión de la Task 8): la muerte en cada compuerta de `cerrarSinVuelta` (sólo filas viejas en
     * `COMPROMETIDO`). Antes de abrir, la copia sigue `ENVIADO` + `COMPROMETIDO`; después del commit, `NO_SE` + `NO_CONCLUYENTE`.
     * Las dos se recuperan igual (§5, sin reverso salido): `NO_SE` + `NO_CONCLUYENTE`, sin reporte, «No se pudo terminar el cobro.».
     */
    @Test fun `cerrarSinVuelta muere en cada compuerta y se recupera igual`() {
        for ((cuando, enLaCopia) in mapOf(
            Compuerta.ANTES_DE_ABRIR to (EstadoDelIntento.ENVIADO to EstadoDelReverso.COMPROMETIDO),
            Compuerta.DESPUES_DEL_COMMIT to (EstadoDelIntento.NO_SE to EstadoDelReverso.NO_CONCLUYENTE),
        )) {
            archivo = File(carpeta.root, "vivo-$cuando.db")
            val copia = File(carpeta.root, "copia-$cuando.db")
            val db = LibretaDatabase.constructor(context, archivo).allowMainThreadQueries().build().also { abiertas += it }
            val vivo = Libreta(db, { reloj }, { pared }, compuerta = { c, op ->
                if (op == "cerrarSinVuelta" && c == cuando) db.openHelper.writableDatabase.execSQL("VACUUM INTO ?", arrayOf(copia.path))
            })
            val v = enviada(vivo)
            assertEquals(Arbitraje.Comprometido, vivo.comprometerAReversar(v.id()))
            assertTrue(vivo.cerrarSinVuelta(v.id()))
            vivo.cerrar()

            archivo = copia
            val otro = libreta(proceso = UUID.randomUUID().toString())
            val antes = otro.buscar(v.id())!!
            assertEquals("$cuando", enLaCopia, antes.estado to antes.reverso)
            otro.recuperarAlArrancar { emptyList() }
            val f = otro.buscar(v.id())!!
            assertEquals("$cuando", EstadoDelIntento.NO_SE, f.estado)
            assertEquals("$cuando", EstadoDelReverso.NO_CONCLUYENTE, f.reverso)
            assertFalse("$cuando", f.pudoEntrar)
            assertFalse("$cuando", f.reversoSalio)
            assertEquals("$cuando", EstadoDelReporte.NO_APLICA, f.reporte)
            assertEquals("$cuando", TextoDeLaCajera.NO_SE_PUDO_TERMINAR, textoDeLaCajera(f, trabajoVivo = false).texto)
            otro.cerrar()
        }
    }

    // Task 17 fix 1: vuelven de LibretaAlTerminarTest sin las cuentas del gancho (no eran del gancho).

    // l
    @Test fun `recuperarSinMotor cierra ANOTADO ENVIADO y COMPROMETIDO de otro proceso`() {
        val otro = libreta(proceso = "otro-proceso")
        val anotada = venta().also { assertTrue(otro.anotar(it)) }
        val sinRespuesta = enviada(otro)
        val comprometida = enviada(otro).also { assertEquals(Arbitraje.Comprometido, otro.comprometerAReversar(it.id())) }
        val l = libreta()
        assertEquals(listOf(anotada.id(), sinRespuesta.id(), comprometida.id()), l.recuperarSinMotor())
        // Los mismos finales que recuperarAlArrancar: NO_SALIO(INTERRUMPIDO), NO_SE, y el reverso NO_CONCLUYENTE sin reporte.
        assertEquals(EstadoDelIntento.NO_SALIO, l.buscar(anotada.id())!!.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, l.buscar(anotada.id())!!.motivoNoSalio)
        assertEquals(EstadoDelIntento.NO_SE, l.buscar(sinRespuesta.id())!!.estado)
        val c = l.buscar(comprometida.id())!!
        assertEquals(EstadoDelIntento.NO_SE, c.estado)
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
        assertThrows(IllegalStateException::class.java) { l.recuperarSinMotor() }
        assertEquals("la venta viva del motor sigue ENVIADO", EstadoDelIntento.ENVIADO, l.buscar(viva.id())!!.estado)
        assertEquals("la de otro proceso sigue ANOTADO", EstadoDelIntento.ANOTADO, l.buscar(deOtro.id())!!.estado)
    }
}
