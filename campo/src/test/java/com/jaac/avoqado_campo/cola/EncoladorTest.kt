package com.jaac.avoqado_campo.cola

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_campo.identidad.AlmacenEnMemoria
import com.jaac.avoqado_campo.identidad.DatosDeActivacion
import com.jaac.avoqado_campo.identidad.QuienSoy
import com.jaac.avoqado_campo.identidad.RelojAnclado
import com.jaac.avoqado_campo.identidad.Sesion
import com.jaac.avoqado_campo.identidad.Sucursal
import com.jaac.avoqado_campo.red.PorSubir
import io.mockk.coEvery
import io.mockk.spyk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.SyncFailedException
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncoladorTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: BaseDeCampo
    private lateinit var dao: PiezaDao
    private val almacen = AlmacenEnMemoria()
    private lateinit var quienSoy: QuienSoy
    private var ahora = Instant.parse("2026-11-10T18:00:00Z").toEpochMilli()
    private val reloj = RelojAnclado(almacen, ahoraDelCelular = { ahora }, transcurrido = { 0L }, arranque = { 1 })
    private lateinit var dirCola: File
    private lateinit var encolador: Encolador
    private val gson = Gson()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), BaseDeCampo::class.java)
            .allowMainThreadQueries().build()
        dao = db.piezaDao()
        quienSoy = QuienSoy(almacen).also {
            it.guardarActivacion(
                DatosDeActivacion("c1", "cred", "s1", "Ana", Sesion("a", "r", "v1"), listOf(Sucursal("v1", "Centro", null))),
            )
        }
        dirCola = File(tmp.root, "cola")
        encolador = nuevoEncolador()
    }

    @After fun tearDown() {
        com.jaac.avoqado_campo.checada.recordarReglaDeSalida(null, null)
        db.close()
    }

    private fun nuevoEncolador() = Encolador(dao, quienSoy, reloj, SecuenciaDeCaptura(almacen), dirCola, env = "dev")

    private fun foto(nombre: String): String = tmp.newFile(nombre).also { it.writeBytes(ByteArray(10) { 7 }) }.absolutePath

    private fun ventaNueva(precio: BigDecimal = BigDecimal("50"), serie: String = "8952 140000 1") = VentaNueva(
        serialNumber = serie,
        precio = precio,
        isPortabilidad = true,
        venueId = "v1",
        evidencias = listOf(
            EvidenciaNueva("Vinculacion", "5512345678", foto("v-${System.nanoTime()}.jpg")),
            EvidenciaNueva("Portabilidad", "5587654321", foto("p-${System.nanoTime()}.jpg")),
        ),
        resumen = "SIM 89521400001",
    )

    private fun checada(archivo: String? = null) = ChecadaNueva("v1", 19.43, -99.13, 12.0, false, archivo, "Entrada")

    private fun evidencia(p: Pieza) = gson.fromJson(p.evidenciaJson, EvidenciaPendiente::class.java)
    private fun json(texto: String?) = JsonParser.parseString(texto).asJsonObject

    private suspend fun rechazar(p: Pieza): Long = p.id.also { dao.actualizar(p.copy(estado = "RECHAZADA", rechazoCode = "PRECIO_CAMBIO")) }

    private fun trigger(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    @Test fun `venta deja la VENTA y sus dos EVIDENCIAS con el texto exacto`() = runBlocking {
        val llave = encolador.venta(quienSoy.generacion, ventaNueva())
        val piezas = dao.pendientesDeVer().first()
        assertEquals(listOf("VENTA", "EVIDENCIA", "EVIDENCIA"), piezas.map { it.tipo })
        val venta = piezas[0]
        assertEquals(llave, venta.llave)
        assertEquals(
            "{\"llave\":\"$llave\",\"serialNumber\":\"89521400001\",\"precioVisto\":50.00,\"ocurrioAt\":\"2026-11-10T18:00:00Z\"," +
                "\"origenHora\":\"RELOJ_DEL_CELULAR\",\"isPortabilidad\":true}",
            venta.cuerpoJson,
        )
        assertEquals(huella("VENTA", "v1", venta.cuerpoJson!!), venta.huella)
        assertEquals("s1", venta.staffId)

        val (vin, por) = piezas.drop(1).map { it to evidencia(it) }
        assertEquals(llave, vin.first.dependeDe)
        assertEquals(llave, por.first.dependeDe)
        assertNull(vin.first.cuerpoJson)
        assertEquals("Vinculacion", vin.second.photoLabel)
        assertEquals("5512345678", vin.second.linkingNumber)
        assertNull(vin.second.portedNumber)
        assertEquals("Portabilidad", por.second.photoLabel)
        assertEquals("5587654321", por.second.portedNumber)
        assertNull(por.second.linkingNumber)
        assertEquals(listOf(1L, 2L), listOf(vin.second.captureSeq, por.second.captureSeq))
        assertEquals(listOf(0, 1), listOf(vin.second.replaceIndex, por.second.replaceIndex))
        assertEquals(quienSoy.aparatoId, vin.second.captureDeviceId)
        assertEquals("2026-11-10T18:00:00Z", vin.second.capturedAt)
        val f = fotosDe(vin.first.fotosJson).single()
        assertEquals(f.url, vin.second.fotoUrl)
        assertEquals("dev/venues/v1/campo/venta/2026-11-10/${vin.first.llave}_vinculacion.jpg", f.ruta)
        assertTrue(File(f.archivo).isFile)
        assertEquals(10L, f.bytes)
        assertFalse(f.subida)
        assertEquals(PorSubir(total = 3, ventas = 1, fotos = 2, checadas = 0, custodia = 0), dao.cuantasPorSubir().first())
        assertEquals(listOf(venta.huella), dao.huellasPorSubir())
        assertEquals(llave, dao.ventaConSerieEnCola("89521400001")?.llave)
        assertEquals(2, dao.archivosVivos().size)
    }

    // ---------- 0.6.0 · Codex r3 #1 y #2: sin entrada no se vende, decidido dentro de la transacción de la venta ----------

    private suspend fun entradaSinRed(abiertoAt: Long = ahora - 60_000, estado: String = EstadoPieza.PENDIENTE): String {
        val llave = "entrada-1"
        dao.insertar(Pieza(tipo = TipoPieza.ENTRADA, llave = llave, staffId = "s1", venueId = "v1", cuerpoJson = "{}", estado = estado, creadaAt = abiertoAt, resumen = "Entrada"))
        dao.guardarTurno(TurnoLocal(staffId = "s1", llaveEntrada = llave, timeEntryId = null, venueId = "v1", abiertoAt = abiertoAt))
        return llave
    }

    private suspend fun ventaSinEntrada(v: VentaNueva) {
        try {
            encolador.venta(quienSoy.generacion, v, exigirEntrada = true)
            fail("debió pedir la entrada")
        } catch (_: SinEntrada) {
        }
        assertTrue("no se escribió nada", dao.pendientesDeVer().first().none { it.tipo == TipoPieza.VENTA || it.tipo == TipoPieza.EVIDENCIA })
        v.evidencias.forEach { assertTrue("las fotos siguen para reintentar", File(it.archivoFoto).isFile) }
    }

    @Test fun `la venta con entrada sin red (por subir) se guarda`() = runBlocking {
        entradaSinRed()
        encolador.venta(quienSoy.generacion, ventaNueva(), exigirEntrada = true)
        assertEquals(1, dao.pendientesDeVer().first().count { it.tipo == TipoPieza.VENTA })
    }

    @Test fun `sin entrada no se escribe la venta`() = runBlocking { ventaSinEntrada(ventaNueva()) }

    @Test fun `con la entrada que el servidor rechazo no se escribe la venta, tambien con un Encolador nuevo`() = runBlocking {
        entradaSinRed(estado = EstadoPieza.RECHAZADA)
        ventaSinEntrada(ventaNueva())
        encolador = nuevoEncolador() // como al matar y reabrir la app: todo sale de Room
        ventaSinEntrada(ventaNueva())
    }

    @Test fun `la venta en otra sucursal que la de la entrada no se escribe (Codex r4 #3)`() = runBlocking {
        entradaSinRed()
        ventaSinEntrada(ventaNueva().copy(venueId = "v2"))
    }

    // Codex r4 #2: «Usar esa entrada» tras YA_TIENE_ENTRADA: la hora del turno es la de la entrada del SERVIDOR.
    @Test fun `usarEntrada guarda la clockInTime que mando el servidor como hora de la entrada`() = runBlocking {
        val e = dao.porLlave(encolador.entrada(quienSoy.generacion, checada()))!!
        dao.actualizar(
            e.copy(
                estado = EstadoPieza.RECHAZADA, rechazoCode = "YA_TIENE_ENTRADA",
                rechazoDatosJson = """{"timeEntryId":"te9","venueId":"v1","clockInTime":"2026-11-10T14:45:00.000Z"}""",
            ),
        )
        encolador.usarEntrada(quienSoy.generacion, e.id, "te9", "v1")
        val t = dao.turnoAhora()!!
        assertEquals("te9", t.timeEntryId)
        assertEquals(Instant.parse("2026-11-10T14:45:00Z").toEpochMilli(), t.abiertoAt)
    }

    @Test fun `usarEntrada sin clockInTime en el detalle deja la hora como estaba`() = runBlocking {
        val e = dao.porLlave(encolador.entrada(quienSoy.generacion, checada()))!!
        dao.actualizar(e.copy(estado = EstadoPieza.RECHAZADA, rechazoCode = "YA_TIENE_ENTRADA", rechazoDatosJson = """{"timeEntryId":"te9"}"""))
        encolador.usarEntrada(quienSoy.generacion, e.id, "te9", "v1")
        assertEquals(ahora, dao.turnoAhora()!!.abiertoAt)
    }

    @Test fun `la hora que fecha la venta es la que decide si el turno ya vencio`() = runBlocking {
        com.jaac.avoqado_campo.checada.recordarReglaDeSalida(
            "v1", com.jaac.avoqado_campo.checada.ReglaDeSalida(corte = java.time.LocalTime.of(22, 0), zona = java.time.ZoneOffset.UTC),
        )
        entradaSinRed(abiertoAt = Instant.parse("2026-11-10T12:00:00Z").toEpochMilli())
        // Corte 22:00 + el margen de 3 h del celular (founder, «B»): a la 01:00 ya no.
        ahora = Instant.parse("2026-11-11T01:00:00Z").toEpochMilli()
        ventaSinEntrada(ventaNueva())
        ahora = Instant.parse("2026-11-11T00:59:59Z").toEpochMilli()
        encolador.venta(quienSoy.generacion, ventaNueva(), exigirEntrada = true)
        assertTrue(dao.pendientesDeVer().first().single { it.tipo == TipoPieza.VENTA }.cuerpoJson!!.contains("2026-11-11T00:59:59Z"))
    }

    @Test fun `precioVisto de caja sale 0 punto 00`() = runBlocking {
        encolador.venta(quienSoy.generacion, ventaNueva(BigDecimal.ZERO))
        assertTrue(dao.pendientesDeVer().first()[0].cuerpoJson!!.contains("\"precioVisto\":0.00,"))
    }

    @Test fun `si la segunda evidencia falla al insertar no queda nada`() = runBlocking {
        trigger(
            "CREATE TRIGGER falla BEFORE INSERT ON piezas WHEN NEW.tipo = 'EVIDENCIA' AND " +
                "(SELECT COUNT(*) FROM piezas WHERE tipo = 'EVIDENCIA') >= 1 BEGIN SELECT RAISE(ABORT, 'falla'); END",
        )
        val v = ventaNueva()
        try { encolador.venta(quienSoy.generacion, v); fail() } catch (_: Exception) {}
        assertTrue(dao.pendientesDeVer().first().isEmpty())
        // Las fotos originales siguen ahí para reintentar, y en `cola/` no quedó ninguna copia.
        v.evidencias.forEach { assertTrue(File(it.archivoFoto).isFile) }
        assertTrue(dirCola.listFiles().isNullOrEmpty())
        trigger("DROP TRIGGER falla")
        encolador.venta(quienSoy.generacion, v) // el reintento encuentra sus fotos
        assertEquals(3, dao.pendientesDeVer().first().size)
        v.evidencias.forEach { assertFalse(File(it.archivoFoto).exists()) } // tras el commit, el original se borra
    }

    /**
     * hz:f04f51bf:D4 — la foto se fuerza al disco ANTES de confirmar la fila. El destino se cambia por `/dev/null`, que acepta los bytes
     * y no se puede sincronizar: si `Encolador` no lo pide, la venta pasa. Sólo en Linux (nube y CI): macOS no contesta error.
     */
    @Test fun `si la foto no se puede forzar al disco no se guarda la venta`() = runBlocking {
        assumeTrue(System.getProperty("os.name") == "Linux")
        dirCola.mkdirs()
        val conDestino = spyk(dao)
        coEvery { conDestino.insertar(match { it.tipo == TipoPieza.EVIDENCIA }) } coAnswers {
            fotosDe(firstArg<Pieza>().fotosJson).forEach { Files.createSymbolicLink(File(it.archivo).toPath(), File("/dev/null").toPath()) }
            callOriginal()
        }
        val v = ventaNueva()
        try {
            Encolador(conDestino, quienSoy, reloj, SecuenciaDeCaptura(almacen), dirCola, env = "dev").venta(quienSoy.generacion, v)
            fail("la venta se guardó sin su foto en el disco")
        } catch (_: SyncFailedException) {
        }
        assertTrue(dao.pendientesDeVer().first().isEmpty())
        v.evidencias.forEach { assertTrue("la foto sigue para reintentar", File(it.archivoFoto).isFile) }
        assertTrue(dirCola.listFiles().isNullOrEmpty())
    }

    // hz:f04f51bf:D8, visto en la SAMSUNG: con el celular lleno el número de captura no cabía y la app se cerraba al vender.
    @Test fun `con el celular lleno la venta no se guarda, se dice por que y la foto sigue para reintentar`() = runBlocking {
        val v = ventaNueva()
        almacen.fallarAlEscribir = { "captura.seq" in it }
        val x = runCatching { encolador.venta(quienSoy.generacion, v) }.exceptionOrNull()
        assertEquals("Revisa que el celular tenga espacio y vuelve a intentar.", x?.let(::porQueNoSeGuardo))
        assertTrue(dao.pendientesDeVer().first().isEmpty())
        v.evidencias.forEach { assertTrue(File(it.archivoFoto).isFile) }
        almacen.fallarAlEscribir = { false }
        encolador.venta(quienSoy.generacion, v)
        val seqs = dao.pendientesDeVer().first().filter { it.tipo == "EVIDENCIA" }.map { evidencia(it).captureSeq }
        assertEquals("ningún número se repite", 2, seqs.toSet().size)
    }

    @Test fun `captureSeq crece y sobrevive a un Encolador nuevo`() = runBlocking {
        encolador.venta(quienSoy.generacion, ventaNueva())
        nuevoEncolador().venta(quienSoy.generacion, ventaNueva(serie = "8952 140000 2"))
        val seqs = dao.pendientesDeVer().first().filter { it.tipo == "EVIDENCIA" }.map { evidencia(it).captureSeq }
        assertEquals(listOf(1L, 2L, 3L, 4L), seqs)
    }

    @Test fun `entrada con foto lleva checkInPhotoUrl igual a la url de su foto y abre el turno`() = runBlocking {
        val llave = encolador.entrada(quienSoy.generacion, checada(foto("selfie.jpg")))
        val p = dao.porLlave(llave)!!
        val f = fotosDe(p.fotosJson).single()
        assertEquals(f.url, json(p.cuerpoJson)["checkInPhotoUrl"].asString)
        assertTrue(f.url.endsWith("%2Fcampo%2Fchecada%2F2026-11-10%2F${llave}_entrada.jpg?alt=media"))
        assertEquals(huella("ENTRADA", "v1", p.cuerpoJson!!), p.huella)
        val t = dao.turno().first()!!
        assertEquals(TurnoLocal(1, "s1", llave, null, "v1", ahora), t)
    }

    @Test fun `salida PorLlave lleva llaveEntrada y dependeDe y cierra el turno`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val s = encolador.salida(quienSoy.generacion, checada())
        val p = dao.porLlave(s)!!
        assertEquals(e, json(p.cuerpoJson)["llaveEntrada"].asString)
        assertFalse(json(p.cuerpoJson).has("timeEntryId"))
        assertEquals(e, p.dependeDe)
        val t = dao.turno().first()!!
        assertNull(t.llaveEntrada)
        assertNull(t.timeEntryId)
    }

    @Test fun `salida sin turno abierto lanza`() = runBlocking {
        try { encolador.salida(quienSoy.generacion, checada()); fail() } catch (_: IllegalStateException) {}
        assertTrue(dao.pendientesDeVer().first().isEmpty())
    }

    @Test fun `corregirVenta crea llave nueva, deja la vieja DESCARTADA y mueve sus evidencias`() = runBlocking {
        val vieja = encolador.venta(quienSoy.generacion, ventaNueva())
        val id = rechazar(dao.porLlave(vieja)!!)
        val nueva = encolador.corregirVenta(quienSoy.generacion, id, BigDecimal("150"))
        assertNotEquals(vieja, nueva)
        assertEquals("DESCARTADA", dao.porLlave(vieja)!!.estado)
        val p = dao.porLlave(nueva)!!
        assertEquals("PENDIENTE", p.estado)
        assertEquals(nueva, json(p.cuerpoJson)["llave"].asString)
        assertTrue(p.cuerpoJson!!.contains("\"precioVisto\":150.00,"))
        assertEquals("la hora de la venta no cambia (Codex r4 #8)", json(dao.porLlave(vieja)!!.cuerpoJson)["ocurrioAt"], json(p.cuerpoJson)["ocurrioAt"])
        assertEquals(huella("VENTA", "v1", p.cuerpoJson!!), p.huella)
        assertEquals(listOf(nueva, nueva), dao.pendientesDeVer().first().filter { it.tipo == "EVIDENCIA" }.map { it.dependeDe })
    }

    @Test fun `corregirEvidencia crea llave y captureSeq nuevos y conserva la foto si no hay otra`() = runBlocking {
        encolador.venta(quienSoy.generacion, ventaNueva())
        val vieja = dao.pendientesDeVer().first().first { it.tipo == "EVIDENCIA" }
        val nueva = encolador.corregirEvidencia(quienSoy.generacion, rechazar(vieja), "5500000000", null)
        assertEquals("DESCARTADA", dao.porLlave(vieja.llave)!!.estado)
        val p = dao.porLlave(nueva)!!
        assertEquals("5500000000", evidencia(p).linkingNumber)
        assertEquals(3L, evidencia(p).captureSeq)
        assertEquals(vieja.dependeDe, p.dependeDe)
        assertEquals(fotosDe(vieja.fotosJson), fotosDe(p.fotosJson))
    }

    @Test fun `la entrada y su turno van juntos - si el turno falla tampoco queda la pieza`() = runBlocking {
        trigger("CREATE TRIGGER falla BEFORE INSERT ON turno BEGIN SELECT RAISE(ABORT, 'falla'); END")
        val selfie = foto("selfie.jpg")
        try { encolador.entrada(quienSoy.generacion, checada(selfie)); fail() } catch (_: Exception) {}
        assertTrue(dao.pendientesDeVer().first().isEmpty())
        assertNull(dao.turno().first())
        assertTrue(File(selfie).isFile)
        assertTrue(dirCola.listFiles().isNullOrEmpty())
    }

    @Test fun `si mover la foto falla no queda la pieza`() = runBlocking {
        try { encolador.entrada(quienSoy.generacion, checada(File(tmp.root, "no-existe.jpg").absolutePath)); fail() } catch (_: Exception) {}
        assertTrue(dao.pendientesDeVer().first().isEmpty())
        assertNull(dao.turno().first())
    }

    @Test fun `usarEntrada rehace la salida encolada con timeEntryId, sin llaveEntrada ni dependeDe`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val s = encolador.salida(quienSoy.generacion, checada(foto("salida.jpg")))
        val vieja = dao.porLlave(s)!!
        encolador.usarEntrada(quienSoy.generacion, dao.porLlave(e)!!.id, "te9", "v1")
        assertEquals("DESCARTADA", dao.porLlave(e)!!.estado)
        assertEquals("DESCARTADA", dao.porLlave(s)!!.estado)
        val nueva = dao.pendientesDeVer().first().single()
        assertEquals("SALIDA", nueva.tipo)
        assertNotEquals(s, nueva.llave)
        val c = json(nueva.cuerpoJson)
        assertEquals("te9", c["timeEntryId"].asString)
        assertEquals(nueva.llave, c["llave"].asString)
        assertFalse(c.has("llaveEntrada"))
        assertNull(nueva.dependeDe)
        assertNotEquals(vieja.huella, nueva.huella)
        assertEquals(huella("SALIDA", "v1", nueva.cuerpoJson!!), nueva.huella)
        val cv = json(vieja.cuerpoJson)
        for (k in listOf("ocurrioAt", "latitude", "longitude", "checkOutPhotoUrl")) assertEquals(cv[k], c[k])
        assertEquals(vieja.fotosJson, nueva.fotosJson)
    }

    @Test fun `usarEntrada con el venueId de otra sucursal no cambia nada`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        encolador.salida(quienSoy.generacion, checada())
        val antes = dao.pendientesDeVer().first()
        val turnoAntes = dao.turno().first()
        try { encolador.usarEntrada(quienSoy.generacion, dao.porLlave(e)!!.id, "te9", "v2"); fail() } catch (_: IllegalArgumentException) {}
        assertEquals(antes, dao.pendientesDeVer().first())
        assertEquals(turnoAntes, dao.turno().first())
    }

    @Test fun `purgar no borra la venta HECHA con evidencia PENDIENTE ni la ENTRADA del turno abierto`() = runBlocking {
        val v = encolador.venta(quienSoy.generacion, ventaNueva())
        dao.marcarHecha(dao.porLlave(v)!!, "{\"paymentId\":\"p1\"}", "HECHA")
        val e = encolador.entrada(quienSoy.generacion, checada())
        dao.marcarHecha(dao.porLlave(e)!!, "{\"timeEntryId\":\"te1\"}", "HECHA")
        val suelta = encolador.aceptarCustodia(quienSoy.generacion, listOf(SimConVersion("8952", 3)), "v1")
        dao.marcarHecha(dao.porLlave(suelta)!!, "{}", "HECHA")
        dao.purgarTerminalesAntesDe(ahora + 1)
        assertEquals("HECHA", dao.porLlave(v)?.estado)
        assertEquals("HECHA", dao.porLlave(e)?.estado)
        assertNull(dao.porLlave(suelta)) // control: lo terminal sin dependientes sí se va
    }

    @Test fun `marcarHecha de la ENTRADA del turno guarda su timeEntryId y la salida va PorId`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        dao.marcarHecha(dao.porLlave(e)!!, "{\"timeEntryId\":\"te1\",\"repetida\":false}", "HECHA")
        assertEquals("te1", dao.turno().first()!!.timeEntryId)
        val s = encolador.salida(quienSoy.generacion, checada())
        val p = dao.porLlave(s)!!
        assertEquals("te1", json(p.cuerpoJson)["timeEntryId"].asString)
        assertFalse(json(p.cuerpoJson).has("llaveEntrada"))
        assertNull(p.dependeDe)
    }

    @Test fun `descartarConHijos de una venta deja su evidencia RECHAZADA SU_VENTA_SE_DESCARTO`() = runBlocking {
        val v = encolador.venta(quienSoy.generacion, ventaNueva())
        dao.descartarConHijos(dao.porLlave(v)!!.id, "SU_VENTA_SE_DESCARTO")
        assertEquals("DESCARTADA", dao.porLlave(v)!!.estado)
        val hijos = dao.pendientesDeVer().first()
        assertEquals(2, hijos.size)
        hijos.forEach {
            assertEquals("RECHAZADA", it.estado)
            assertEquals("SU_VENTA_SE_DESCARTO", it.rechazoCode)
            assertEquals("Su venta ya no se va a subir", it.rechazoMensaje)
        }
    }

    @Test fun `descartarConHijos de la ENTRADA del turno cierra el turno`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        dao.descartarConHijos(dao.porLlave(e)!!.id, "SU_ENTRADA_SE_DESCARTO")
        assertNull(dao.turno().first()!!.llaveEntrada)
    }

    @Test fun `tras usarEntrada sin salida encolada, la salida va con timeEntryId y sin dependeDe`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        encolador.usarEntrada(quienSoy.generacion, dao.porLlave(e)!!.id, "te9", "v1")
        val p = dao.porLlave(encolador.salida(quienSoy.generacion, checada()))!!
        assertEquals("te9", json(p.cuerpoJson)["timeEntryId"].asString)
        assertFalse(json(p.cuerpoJson).has("llaveEntrada"))
        assertNull(p.dependeDe)
    }

    @Test fun `salida de otra sucursal que la del turno lanza y no escribe nada`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        val antes = dao.pendientesDeVer().first()
        val turnoAntes = dao.turno().first()
        try { encolador.salida(quienSoy.generacion, checada().copy(venueId = "v2")); fail() } catch (_: IllegalArgumentException) {}
        assertEquals(antes, dao.pendientesDeVer().first())
        assertEquals(turnoAntes, dao.turno().first())
    }

    @Test fun `entrada con un turno ya abierto lanza y no escribe nada`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        val turnoAntes = dao.turno().first()
        try { encolador.entrada(quienSoy.generacion, checada()); fail() } catch (_: IllegalStateException) {}
        assertEquals(1, dao.pendientesDeVer().first().size)
        assertEquals(turnoAntes, dao.turno().first())
    }

    @Test fun `corregir sólo una pieza RECHAZADA`() = runBlocking {
        val v = encolador.venta(quienSoy.generacion, ventaNueva())
        try { encolador.corregirVenta(quienSoy.generacion, dao.porLlave(v)!!.id, BigDecimal("150")); fail() } catch (_: IllegalArgumentException) {}
        val ev = dao.pendientesDeVer().first().first { it.tipo == "EVIDENCIA" }
        try { encolador.corregirEvidencia(quienSoy.generacion, ev.id, "5500000000", null); fail() } catch (_: IllegalArgumentException) {}
        assertEquals(3, dao.pendientesDeVer().first().size)
    }

    @Test fun `dos ventas a la vez - la que falla no deja a la otra sin sus fotos`() = runBlocking {
        trigger(
            "CREATE TRIGGER falla BEFORE INSERT ON piezas WHEN NEW.resumen = 'falla' AND NEW.tipo = 'EVIDENCIA' AND " +
                "(SELECT COUNT(*) FROM piezas WHERE resumen = 'falla' AND tipo = 'EVIDENCIA') >= 1 " +
                "BEGIN SELECT RAISE(ABORT, 'falla'); END",
        )
        // ponytail: carrera real, sin ganchos; 30 vueltas para que el cruce (el catch de A durante la transacción de B) salga.
        repeat(30) {
            val fallida = ventaNueva(serie = "8952 1400 A$it").copy(resumen = "falla")
            val buena = ventaNueva(serie = "8952 1400 B$it")
            coroutineScope {
                val a = async(Dispatchers.IO) { runCatching { encolador.venta(quienSoy.generacion, fallida) } }
                val b = async(Dispatchers.IO) { encolador.venta(quienSoy.generacion, buena) }
                assertTrue(a.await().isFailure)
                b.await()
            }
            fallida.evidencias.forEach { assertTrue(File(it.archivoFoto).isFile) }
        }
        val piezas = dao.pendientesDeVer().first()
        assertEquals(90, piezas.size)
        assertTrue(piezas.none { it.resumen == "falla" })
        piezas.flatMap { fotosDe(it.fotosJson) }.forEach { assertTrue("sin archivo: ${it.archivo}", File(it.archivo).isFile) }
        assertEquals(60, dirCola.listFiles()!!.size)
    }

    @Test fun `custodia lleva el cuerpo exacto`() = runBlocking {
        val a = encolador.aceptarCustodia(quienSoy.generacion, listOf(SimConVersion("A1", 2), SimConVersion("B2", 0)), "v1")
        assertEquals("{\"sims\":[{\"serialNumber\":\"A1\",\"custodyVersion\":2},{\"serialNumber\":\"B2\",\"custodyVersion\":0}]}", dao.porLlave(a)!!.cuerpoJson)
        val r = encolador.rechazarCustodia(quienSoy.generacion, SimConVersion("C3", 5), "v1")
        val p = dao.porLlave(r)!!
        assertEquals("CUSTODIA_RECHAZAR", p.tipo)
        assertEquals("{\"serialNumber\":\"C3\",\"custodyVersion\":5}", p.cuerpoJson)
        assertEquals(huella("CUSTODIA_RECHAZAR", "v1", p.cuerpoJson!!), p.huella)
    }

    @Test fun `una SIM con su custodia viva no recibe otra decision`() = runBlocking {
        encolador.aceptarCustodia(quienSoy.generacion, listOf(SimConVersion("A1", 2)), "v1")
        for (intento in listOf<suspend () -> Unit>(
            { encolador.rechazarCustodia(quienSoy.generacion, SimConVersion("a 1", 2), "v1") },
            { encolador.aceptarCustodia(quienSoy.generacion, listOf(SimConVersion("B2", 0), SimConVersion("A1", 2)), "v1") },
        )) {
            try { intento(); fail("debió lanzar") } catch (_: SimYaEnCola) {}
        }
        assertEquals(1, dao.pendientesDeVer().first().size)
    }

    @Test fun `decidir otra vez descarta la vieja en la misma transaccion`() = runBlocking {
        val vieja = dao.porLlave(encolador.rechazarCustodia(quienSoy.generacion, SimConVersion("A1", 3), "v1"))!!
        dao.actualizar(vieja.copy(estado = "RECHAZADA", rechazoCode = "ASIGNACION_CAMBIO"))
        val nueva = encolador.aceptarCustodia(quienSoy.generacion, listOf(SimConVersion("A1", 4)), "v1", reemplaza = listOf(vieja.id))
        assertEquals("DESCARTADA", dao.porId(vieja.id)!!.estado)
        assertEquals(listOf(nueva), dao.pendientesDeVer().first().map { it.llave })
        // Sólo una RECHAZADA de custodia se reemplaza; si no, nada cambia.
        try {
            encolador.rechazarCustodia(quienSoy.generacion, SimConVersion("Z9", 1), "v1", reemplaza = listOf(dao.porLlave(nueva)!!.id)); fail("debió lanzar")
        } catch (_: IllegalArgumentException) {}
        assertEquals(listOf(nueva), dao.pendientesDeVer().first().map { it.llave })
    }

    @Test fun `evidenciaSuelta lleva paymentId y verificationId sin dependeDe`() = runBlocking {
        val k = encolador.evidenciaSuelta(quienSoy.generacion, EvidenciaSueltaNueva("v1", "pay1", "ver1", "Vinculacion", "5511112222", foto("s.jpg"), "Corregir"))
        val p = dao.porLlave(k)!!
        assertNull(p.dependeDe)
        val ev = evidencia(p)
        assertEquals("pay1", ev.paymentId)
        assertEquals("ver1", ev.verificationId)
        assertEquals(1L, ev.captureSeq)
    }

    @Test fun `mientras se borra el celular el Encolador lanza y no deja fila`() = runBlocking {
        quienSoy.marcarLimpiando(true)
        try { encolador.venta(quienSoy.generacion, ventaNueva()); fail() } catch (_: CelularBorrandose) {}
        assertTrue(dao.pendientesDeVer().first().isEmpty())
        assertTrue(quienSoy.limpiando)
    }

    /** H2: borrado y activación de otra persona entre el toque y la escritura (la checada espera hasta 10 s al GPS). */
    private fun otraPersona() {
        quienSoy.empezarLimpiezaSi(quienSoy.generacion); quienSoy.borrarTodo(); quienSoy.marcarLimpiando(false)
        quienSoy.guardarActivacion(
            DatosDeActivacion("c2", "cred2", "s2", "Beto", Sesion("b", "r2", "v1"), listOf(Sucursal("v1", "Centro", null))),
        )
    }

    @Test fun `con la generacion de antes de un borrado no escribe nada en ninguna escritura y lanza (H2)`() = runBlocking {
        val vieja = quienSoy.generacion
        val selfie = foto("selfie.jpg")
        val v = ventaNueva()
        otraPersona()
        val escrituras = listOf<suspend () -> Unit>(
            { encolador.venta(vieja, v) },
            { encolador.entrada(vieja, checada(selfie)) },
            { encolador.salida(vieja, checada()) },
            { encolador.aceptarCustodia(vieja, listOf(SimConVersion("A1", 1)), "v1") },
            { encolador.rechazarCustodia(vieja, SimConVersion("B2", 1), "v1") },
            { encolador.evidenciaSuelta(vieja, EvidenciaSueltaNueva("v1", "p", "ver", "Vinculacion", null, selfie, "r")) },
            { encolador.corregirVenta(vieja, 1L, BigDecimal("150")) },
            { encolador.corregirEvidencia(vieja, 1L, null, selfie) },
            { encolador.usarEntrada(vieja, 1L, "te9", "v1") },
        )
        escrituras.forEachIndexed { i, escribir ->
            try { escribir(); fail("la escritura $i debió lanzar") } catch (_: CelularBorrandose) {}
        }
        assertTrue(dao.pendientesDeVer().first().isEmpty())
        assertNull(dao.turnoAhora())
        assertTrue(dirCola.listFiles().isNullOrEmpty()) // ninguna foto copiada
        assertTrue(File(selfie).isFile) // y la original sigue donde estaba
        v.evidencias.forEach { assertTrue(File(it.archivoFoto).isFile) }
    }

    @Test fun `con la generacion vigente de la persona nueva si escribe, a su nombre (H2)`() = runBlocking {
        otraPersona()
        val llave = encolador.entrada(quienSoy.generacion, checada(foto("selfie.jpg")))
        assertEquals("s2", dao.porLlave(llave)!!.staffId)
        assertEquals("s2", dao.turnoAhora()!!.staffId)
    }

    @Test fun `una segunda venta de la misma SIM viva lanza y no escribe nada`() = runBlocking {
        encolador.venta(quienSoy.generacion, ventaNueva())
        val otra = ventaNueva(serie = "8952140000 1") // la misma, escrita distinto
        try { encolador.venta(quienSoy.generacion, otra); fail() } catch (_: SimYaEnCola) {}
        assertEquals(3, dao.pendientesDeVer().first().size)
        otra.evidencias.forEach { assertTrue(File(it.archivoFoto).isFile) } // sus fotos siguen donde estaban
        // Descartada la primera, ya se puede volver a vender.
        dao.ventasVivas().single().let { dao.actualizar(it.copy(estado = EstadoPieza.DESCARTADA)) }
        encolador.venta(quienSoy.generacion, otra)
        Unit
    }

    // ---------- 0.7.0 · la comida ----------

    private suspend fun inicioDeComida() = encolador.apartarComida(quienSoy.generacion, TipoPieza.COMIDA_INICIO, "v1")
    private suspend fun finDeComida() = encolador.apartarComida(quienSoy.generacion, TipoPieza.COMIDA_FIN, "v1")
    private suspend fun completar(id: Long, u: ChecadaNueva? = checada()) = dao.porLlave(encolador.completarChecada(quienSoy.generacion, id, u))!!
    private suspend fun enComidaNoVende() {
        val antes = dao.pendientesDeVer().first()
        try { encolador.venta(quienSoy.generacion, ventaNueva(), exigirEntrada = true); fail("debió decir que está en su comida") } catch (_: EnComida) {}
        assertEquals(antes, dao.pendientesDeVer().first())
    }
    private suspend fun siVende() { encolador.venta(quienSoy.generacion, ventaNueva(serie = "8952${System.nanoTime()}"), exigirEntrada = true) }
    private suspend fun noDeja(bloque: suspend () -> Unit) {
        val antes = dao.pendientesDeVer().first().size
        val turno = dao.turnoAhora()
        try { bloque(); fail("debió negarse") } catch (_: IllegalStateException) {}
        assertEquals(antes, dao.pendientesDeVer().first().size)
        assertEquals(turno, dao.turnoAhora())
    }

    @Test fun `la comida detiene la venta desde el toque, antes del GPS, y terminarla la regresa`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        inicioDeComida()
        enComidaNoVende()
        encolador = nuevoEncolador() // al matar y reabrir la app sigue igual
        enComidaNoVende()
        ahora += 42 * 60_000
        finDeComida()
        siVende()
    }

    @Test fun `a los 45 minutos se puede vender aunque nadie toque nada`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        inicioDeComida()
        ahora += 45 * 60_000 - 1
        enComidaNoVende()
        ahora += 1
        siVende()
    }

    @Test fun `una sola comida por turno, y nada sin turno abierto`() = runBlocking {
        noDeja { inicioDeComida() }
        encolador.entrada(quienSoy.generacion, checada())
        noDeja { finDeComida() }
        inicioDeComida()
        noDeja { inicioDeComida() }
        ahora += 60_000
        finDeComida()
        noDeja { finDeComida() }
        noDeja { inicioDeComida() }
    }

    @Test fun `el inicio y el fin llevan la hora del toque, su ubicacion y de quien dependen`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val i = inicioDeComida()
        ahora += 8_000 // lo que tardó el GPS
        val inicio = completar(i)
        assertEquals("COMIDA_INICIO", inicio.tipo); assertEquals("PENDIENTE", inicio.estado); assertEquals(e, inicio.dependeDe)
        val c = json(inicio.cuerpoJson)
        assertEquals("2026-11-10T18:00:00Z", c["ocurrioAt"].asString)
        assertEquals(e, c["llaveEntrada"].asString)
        assertEquals(19.43, c["latitude"].asDouble, 0.0)
        assertFalse(c.has("timeEntryId")); assertFalse(c.has("llaveInicio"))
        val fin = completar(finDeComida(), null)
        val f = json(fin.cuerpoJson)
        assertEquals(inicio.llave, f["llaveInicio"].asString); assertEquals(inicio.llave, fin.dependeDe)
        assertFalse(f.has("latitude")); assertFalse(f.has("llaveEntrada"))
        assertEquals(PorSubir(total = 3, ventas = 0, fotos = 0, checadas = 3, custodia = 0), dao.cuantasPorSubir().first())
    }

    @Test fun `con la entrada ya subida el inicio va con su timeEntryId`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        dao.marcarHecha(dao.porLlave(e)!!, "{\"timeEntryId\":\"te1\"}", "HECHA")
        val inicio = completar(inicioDeComida())
        assertEquals("te1", json(inicio.cuerpoJson)["timeEntryId"].asString)
        assertNull(inicio.dependeDe)
    }

    @Test fun `marca su salida mientras la comida espera el GPS - las dos se guardan`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val i = inicioDeComida()
        ahora += 5_000
        encolador.salida(quienSoy.generacion, checada())
        assertEquals(e, completar(i, null).dependeDe)
        assertNull(dao.turnoAhora()!!.llaveEntrada)
    }

    @Test fun `si la app muere esperando el GPS, al volver se completa sin ubicacion`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        val i = inicioDeComida()
        encolador = nuevoEncolador()
        assertEquals(1, encolador.completarApartadas())
        assertEquals("PENDIENTE", dao.porId(i)!!.estado)
        enComidaNoVende()
    }

    @Test fun `una entrada nueva empieza sin comida`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        inicioDeComida()
        encolador.salida(quienSoy.generacion, checada())
        ahora += 60_000
        encolador.entrada(quienSoy.generacion, checada())
        siVende()
        inicioDeComida()
        enComidaNoVende()
    }

    @Test fun `usarEntrada rehace inicio, fin y salida en ese orden, cada uno con su llave nueva`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val i = completar(inicioDeComida())
        val f = completar(finDeComida())
        encolador.salida(quienSoy.generacion, checada())
        encolador.usarEntrada(quienSoy.generacion, dao.porLlave(e)!!.id, "te9", "v1")
        val vivas = dao.pendientesDeVer().first().sortedBy { it.id }
        assertEquals(listOf("COMIDA_INICIO", "COMIDA_FIN", "SALIDA"), vivas.map { it.tipo })
        assertTrue(vivas.none { it.llave == i.llave || it.llave == f.llave })
        assertEquals("te9", json(vivas[0].cuerpoJson)["timeEntryId"].asString); assertNull(vivas[0].dependeDe)
        assertEquals(vivas[0].llave, json(vivas[1].cuerpoJson)["llaveInicio"].asString); assertEquals(vivas[0].llave, vivas[1].dependeDe)
        assertEquals("te9", json(vivas[2].cuerpoJson)["timeEntryId"].asString)
        vivas.forEach { assertEquals(huella(it.tipo, "v1", it.cuerpoJson!!), it.huella) }
    }

    @Test fun `usarEntrada con la comida en curso - sigue en comida y su fin cuelga del inicio nuevo`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        completar(inicioDeComida())
        encolador.usarEntrada(quienSoy.generacion, dao.porLlave(e)!!.id, "te9", "v1")
        enComidaNoVende()
        val nuevo = dao.pendientesDeVer().first().single()
        assertEquals(nuevo.llave, completar(finDeComida()).dependeDe)
    }

    @Test fun `usarEntrada mientras la comida espera el GPS - toma la entrada que quedo en el turno`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val i = inicioDeComida()
        encolador.usarEntrada(quienSoy.generacion, dao.porLlave(e)!!.id, "te9", "v1")
        val inicio = completar(i)
        assertEquals("te9", json(inicio.cuerpoJson)["timeEntryId"].asString); assertNull(inicio.dependeDe)
    }

    @Test fun `quitar la entrada mientras la comida espera el GPS - la comida queda RECHAZADA, no colgada`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val i = inicioDeComida()
        dao.descartarConHijos(dao.porLlave(e)!!.id, "SU_ENTRADA_SE_DESCARTO")
        assertEquals(0, encolador.completarApartadas())
        assertEquals("RECHAZADA", dao.porId(i)!!.estado)
        assertNull(dao.turnoAhora()!!.comidaLlave)
    }

    @Test fun `descartar la entrada rechaza la comida y su fin`() = runBlocking {
        val e = encolador.entrada(quienSoy.generacion, checada())
        val i = completar(inicioDeComida()); val f = completar(finDeComida())
        dao.descartarConHijos(dao.porLlave(e)!!.id, "SU_ENTRADA_SE_DESCARTO")
        assertEquals("SU_ENTRADA_SE_DESCARTO", dao.porLlave(i.llave)!!.rechazoCode)
        assertEquals("RECHAZADA", dao.porLlave(f.llave)!!.estado)
        assertEquals("SU_COMIDA_SE_DESCARTO", dao.porLlave(f.llave)!!.rechazoCode)
        assertNull(dao.turnoAhora()!!.comidaInicioAt)
    }

    @Test fun `un inicio rechazado por cualquier codigo regresa la venta, y uno viejo no toca la comida de hoy`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        val i = completar(inicioDeComida())
        dao.rechazar(i, "LLAVE_REUSADA", "m")
        siVende()
        inicioDeComida() // se puede volver a marcar
        dao.rechazar(i, "LLAVE_REUSADA", "m")
        enComidaNoVende()
    }

    @Test fun `purgar no borra el inicio de la comida del turno`() = runBlocking {
        encolador.entrada(quienSoy.generacion, checada())
        val i = completar(inicioDeComida())
        dao.marcarHecha(i, "{\"timeEntryId\":\"te1\"}", "HECHA")
        dao.purgarTerminalesAntesDe(ahora + 1)
        assertEquals("HECHA", dao.porLlave(i.llave)?.estado)
    }
}
