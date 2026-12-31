package com.jaac.avoqado_campo.pendientes

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.jaac.avoqado_campo.cola.BaseDeCampo
import com.jaac.avoqado_campo.cola.Disparador
import com.jaac.avoqado_campo.cola.Encolador
import com.jaac.avoqado_campo.cola.EstadoPieza
import com.jaac.avoqado_campo.cola.EvidenciaNueva
import com.jaac.avoqado_campo.cola.EvidenciaSueltaNueva
import com.jaac.avoqado_campo.cola.Pieza
import com.jaac.avoqado_campo.cola.PiezaDao
import com.jaac.avoqado_campo.cola.SecuenciaDeCaptura
import com.jaac.avoqado_campo.cola.SubidorDeGracia
import com.jaac.avoqado_campo.cola.TipoPieza
import com.jaac.avoqado_campo.cola.VentaNueva
import com.jaac.avoqado_campo.cola.rechazar
import com.jaac.avoqado_campo.copia.RepositorioDeCopia
import com.jaac.avoqado_campo.identidad.AlmacenEnMemoria
import com.jaac.avoqado_campo.identidad.DatosDeActivacion
import com.jaac.avoqado_campo.identidad.EstadoDelCelular
import com.jaac.avoqado_campo.identidad.Identidad
import com.jaac.avoqado_campo.identidad.QuienSoy
import com.jaac.avoqado_campo.identidad.RelojAnclado
import com.jaac.avoqado_campo.identidad.Sesion
import com.jaac.avoqado_campo.identidad.Sucursal
import com.jaac.avoqado_campo.red.Conectividad
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PendientesViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: BaseDeCampo
    private lateinit var dao: PiezaDao
    private val almacen = AlmacenEnMemoria()
    private val quienSoy = QuienSoy(almacen)
    private lateinit var encolador: Encolador
    private val conectividad = mockk<Conectividad>()
    private var vm: PendientesViewModel? = null

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(Disparador)
        every { Disparador.ahora(any()) } just runs
        every { conectividad.hayRed() } returns true
        every { conectividad.cambios } returns MutableStateFlow(true)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), BaseDeCampo::class.java)
            .allowMainThreadQueries().build()
        dao = db.piezaDao()
        quienSoy.guardarActivacion(
            DatosDeActivacion(
                "c1", "c".repeat(64), "s1", "Ana", Sesion("a", "r", "v1"),
                listOf(Sucursal("v1", "Centro", null), Sucursal("v2", "Norte", null)),
            ),
        )
        val reloj = RelojAnclado(almacen, ahoraDelCelular = { 1_762_800_000_000 }, transcurrido = { 0L }, arranque = { 1 })
        encolador = Encolador(dao, quienSoy, reloj, SecuenciaDeCaptura(almacen), File(tmp.root, "cola"), env = "dev")
    }

    @After fun tearDown() {
        vm?.viewModelScope?.cancel()
        unmockkObject(Disparador)
        Dispatchers.resetMain()
        db.close()
    }

    private val galeria = mockk<com.jaac.avoqado_campo.fotos.Galeria>()

    private fun nuevoVm(dao: PiezaDao = this.dao, encolador: Encolador = this.encolador) = PendientesViewModel(
        dao, encolador, quienSoy, mockk<RepositorioDeCopia>(relaxed = true), conectividad,
        ApplicationProvider.getApplicationContext<Context>(), galeria,
    ).also { vm = it }

    private fun foto() = tmp.newFile("f${System.nanoTime()}.jpg").also { it.writeBytes(ByteArray(10) { 7 }) }.absolutePath

    private suspend fun ventaRechazada(code: String, datos: String?): Pieza {
        val llave = encolador.venta(quienSoy.generacion, 
            VentaNueva("89521400001", BigDecimal("50"), false, "v1", listOf(EvidenciaNueva("Vinculacion", "5512345678", foto())), "SIM 89521400001"),
        )
        val v = dao.porLlave(llave)!!
        dao.rechazar(v, code, "El precio cambió: ahora es \$150.00.", datos)
        return dao.porId(v.id)!!
    }

    private suspend fun esperar(condicion: suspend () -> Boolean) = withTimeout(5_000) { while (!condicion()) delay(10) }

    private fun yo(estado: EstadoDelCelular = EstadoDelCelular.VINCULADO) =
        Identidad(estado, "s1", "Ana", listOf(Sucursal("v1", "Centro", null), Sucursal("v2", "Norte", null)), "v1", false, false, null)

    private fun pieza(tipo: String, estado: String, code: String? = null, mensaje: String? = null, datos: String? = null, venue: String = "v1") =
        Pieza(id = 7, tipo = tipo, llave = "k7", staffId = "s1", venueId = venue, cuerpoJson = "{}", estado = estado,
            rechazoCode = code, rechazoMensaje = mensaje, rechazoDatosJson = datos, creadaAt = 0, resumen = "Algo")

    private fun acciones(f: FilaPendiente) = f.botones.map { it.accion }

    // D3 · «Usar esa entrada» sólo para una entrada del MISMO día: la de otro día es una salida olvidada (Isaac, 267 h).
    @Test fun `D3 - la entrada abierta de otro dia no se ofrece para usar`() {
        val nueve = java.time.Instant.parse("2026-11-09T15:00:00Z") // 09:00 en CDMX
        val veinte = java.time.Instant.parse("2026-11-20T15:00:00Z").toEpochMilli()
        val vieja = pieza(TipoPieza.ENTRADA, EstadoPieza.RECHAZADA, "YA_TIENE_ENTRADA", "Ya tienes una entrada",
            """{"timeEntryId":"te1","venueId":"v1","clockInTime":"$nueve"}""").copy(creadaAt = veinte)
        val f = filaDe(vieja, yo(), true, emptySet())
        assertEquals("Tu entrada de otro día sigue abierta: pídele a tu supervisor que la cierre", f.texto)
        assertEquals(listOf(Accion.QUITAR), acciones(f))

        val mismoDia = vieja.copy(creadaAt = nueve.toEpochMilli() + 3 * 3_600_000L)
        assertEquals(listOf(Accion.USAR_ENTRADA, Accion.QUITAR), acciones(filaDe(mismoDia, yo(), true, emptySet())))
    }

    @Test fun `precio cambio ofrece corregir a 150 y al tocarlo queda una venta nueva con ese precio y otra llave`() = runBlocking {
        val vieja = ventaRechazada("PRECIO_CAMBIO", """{"code":"PRECIO_CAMBIO","message":"x","precioActual":"150.00"}""")
        val m = nuevoVm()
        val fila = m.filas.first { l -> l.any { it.id == vieja.id } }.first { it.id == vieja.id }
        assertEquals(listOf("Corregir a \$150.00", "Quitar de mi celular"), fila.botones.map { it.texto })

        m.corregirPrecio(vieja.id)
        esperar { dao.porId(vieja.id)?.estado == EstadoPieza.DESCARTADA }
        val nueva = dao.siguientesParaSubir().single { it.tipo == TipoPieza.VENTA }
        assertNotEquals(vieja.llave, nueva.llave)
        assertEquals("150.00", JsonParser.parseString(nueva.cuerpoJson).asJsonObject["precioVisto"].asString)
        // Su evidencia ahora depende de la venta nueva.
        assertEquals(nueva.llave, dao.siguientesParaSubir().single { it.tipo == TipoPieza.EVIDENCIA }.dependeDe)
    }

    @Test fun `la foto de una correccion - la reemplazada y la no enviada al salir con Atras se borran (H5)`() = runBlocking {
        val llave = encolador.evidenciaSuelta(
            quienSoy.generacion, EvidenciaSueltaNueva("v1", "pay1", "ver1", "Vinculacion", null, foto(), "SIM 1"),
        )
        dao.rechazar(dao.porLlave(llave)!!, "FOTO_NO_SUBIO", "La foto no subió")
        val m = nuevoVm()
        m.empezarCorreccion(dao.porLlave(llave)!!.id)
        esperar { m.estado.value.let { it.corrigiendo != null && !it.ocupado } }
        val primera = File(foto())
        val segunda = File(foto())
        m.alTomarFoto(primera.path)
        m.alTomarFoto(segunda.path)
        assertFalse(primera.exists())
        assertTrue(segunda.exists())

        ViewModelStore().apply { put("pendientes", m) }.clear() // Atrás: la pantalla se va sin enviar
        assertFalse(segunda.exists())
    }

    // Foto de la galería (founder: simplificar): mientras se copia no se guarda ni se cancela; buena reemplaza, mala deja la anterior.
    @Test fun `mientras se copia la foto de la galeria no se guarda ni se cancela la correccion`() = runBlocking {
        val llave = encolador.evidenciaSuelta(
            quienSoy.generacion, EvidenciaSueltaNueva("v1", "pay1", "ver1", "Vinculacion", null, foto(), "SIM 1"),
        )
        dao.rechazar(dao.porLlave(llave)!!, "FOTO_NO_SUBIO", "La foto no subió")
        val espera = CompletableDeferred<File>()
        coEvery { galeria.copiar(any()) } coAnswers { espera.await() }
        val m = nuevoVm()
        m.empezarCorreccion(dao.porLlave(llave)!!.id)
        esperar { m.estado.value.let { it.corrigiendo != null && !it.ocupado } }
        val vieja = File(foto())
        m.alTomarFoto(vieja.path)
        m.alElegirDeGaleria(mockk())
        esperar { m.estado.value.copiandoFoto }
        m.enviarCorreccion()
        assertEquals("Espera a que se guarde la foto.", m.estado.value.error)
        m.cancelarCorreccion()
        assertTrue("atrás no la cierra mientras copia", m.estado.value.corrigiendo != null)
        assertEquals(EstadoPieza.RECHAZADA, dao.porLlave(llave)!!.estado)
        val nueva = File(foto())
        espera.complete(nueva)
        esperar { m.estado.value.corrigiendo?.foto == nueva.path && !m.estado.value.copiandoFoto }
        assertFalse(vieja.exists())
    }

    @Test fun `si la copia de la galeria falla, la correccion conserva la foto anterior y lo dice`() = runBlocking {
        val llave = encolador.evidenciaSuelta(
            quienSoy.generacion, EvidenciaSueltaNueva("v1", "pay1", "ver1", "Vinculacion", null, foto(), "SIM 1"),
        )
        dao.rechazar(dao.porLlave(llave)!!, "FOTO_NO_SUBIO", "La foto no subió")
        coEvery { galeria.copiar(any()) } throws com.jaac.avoqado_campo.fotos.ImagenIlegible()
        val m = nuevoVm()
        m.empezarCorreccion(dao.porLlave(llave)!!.id)
        esperar { m.estado.value.let { it.corrigiendo != null && !it.ocupado } }
        val vieja = foto()
        m.alTomarFoto(vieja)
        m.alElegirDeGaleria(mockk())
        esperar { !m.estado.value.copiandoFoto && m.estado.value.error != null }
        assertEquals(vieja, m.estado.value.corrigiendo!!.foto)
        assertTrue(m.estado.value.error!!.startsWith("No se pudo leer esa imagen"))
    }

    @Test fun `la foto de una correccion que se esta enviando no la borran ni otra foto ni Atras, y Atras no la cancela (H5)`() = runBlocking {
        val llave = encolador.evidenciaSuelta(
            quienSoy.generacion, EvidenciaSueltaNueva("v1", "pay1", "ver1", "Vinculacion", null, foto(), "SIM 1"),
        )
        dao.rechazar(dao.porLlave(llave)!!, "FOTO_NO_SUBIO", "La foto no subió")
        val espera = CompletableDeferred<Unit>()
        val enVuelo = mockk<Encolador>()
        coEvery { enVuelo.corregirEvidencia(any(), any(), any(), any()) } coAnswers {
            espera.await()
            encolador.corregirEvidencia(arg(0), arg(1), arg(2), arg(3)) // el de verdad, ya con la pantalla cerrada
        }
        val m = PendientesViewModel(
            dao, enVuelo, quienSoy, mockk(relaxed = true), conectividad, ApplicationProvider.getApplicationContext(),
        ).also { vm = it }
        m.empezarCorreccion(dao.porLlave(llave)!!.id)
        esperar { m.estado.value.let { it.corrigiendo != null && !it.ocupado } }
        val entregada = File(foto())
        m.alTomarFoto(entregada.path)
        m.enviarCorreccion()
        esperar { m.estado.value.ocupado }

        val otra = File(foto())
        m.alTomarFoto(otra.path)
        assertFalse(otra.exists()) // con una enviándose, la nueva es la que sobra
        ViewModelStore().apply { put("pendientes", m) }.clear() // Atrás con el envío en vuelo
        assertTrue(entregada.exists())
        espera.complete(Unit)
        // Atrás a media acción no la pierde: la corrección queda guardada con llave nueva y la vieja DESCARTADA.
        esperar { dao.porLlave(llave)!!.estado == EstadoPieza.DESCARTADA }
        val nueva = dao.siguientesParaSubir().single { it.tipo == TipoPieza.EVIDENCIA }
        assertNotEquals(llave, nueva.llave)
        assertEquals(EstadoPieza.PENDIENTE, nueva.estado)
    }

    @Test fun `quitar descarta la venta y rechaza a sus evidencias`() = runBlocking {
        val v = ventaRechazada("SIM_YA_VENDIDA", null)
        val m = nuevoVm()
        m.quitar(v.id)
        esperar { dao.porId(v.id)?.estado == EstadoPieza.DESCARTADA }
        val ev = dao.hijosPorSubir(v.llave).single()
        assertEquals(EstadoPieza.RECHAZADA, ev.estado)
        assertEquals("SU_VENTA_SE_DESCARTO", ev.rechazoCode)
    }

    // hz:f04f51bf:D8 — con el celular lleno la base no deja escribir: antes la app se cerraba sola.
    @Test fun `con el celular lleno, quitar dice por que no se guardo y la app sigue`() = runBlocking {
        val v = ventaRechazada("SIM_YA_VENDIDA", null)
        val lleno = spyk(dao)
        coEvery { lleno.descartarConHijos(any(), any()) } throws SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
        val m = nuevoVm(lleno)
        m.quitar(v.id)
        esperar { m.estado.value.error != null }
        assertEquals(SIN_ESPACIO, m.estado.value.error)
        assertFalse(m.estado.value.ocupado)
        assertEquals(EstadoPieza.RECHAZADA, dao.porId(v.id)!!.estado)
    }

    @Test fun `con el celular lleno, corregir el precio dice por que no se guardo y la app sigue`() = runBlocking {
        val v = ventaRechazada("PRECIO_CAMBIO", """{"code":"PRECIO_CAMBIO","message":"x","precioActual":"150.00"}""")
        val lleno = spyk(encolador)
        coEvery { lleno.corregirVenta(any(), any(), any()) } throws SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
        val m = nuevoVm(encolador = lleno)
        m.corregirPrecio(v.id)
        esperar { m.estado.value.error != null }
        assertEquals(SIN_ESPACIO, m.estado.value.error)
        assertFalse(m.estado.value.ocupado)
    }

    @Test fun `si la foto no cupo dice que falta espacio, y solo si ya no esta pide tomarla otra vez`() = runBlocking {
        val llave = encolador.evidenciaSuelta(
            quienSoy.generacion, EvidenciaSueltaNueva("v1", "pay1", "ver1", "Vinculacion", null, foto(), "SIM 1"),
        )
        dao.rechazar(dao.porLlave(llave)!!, "FOTO_NO_SUBIO", "La foto no subió")
        val lleno = spyk(encolador)
        coEvery { lleno.corregirEvidencia(any(), any(), any(), any()) } throws IOException("write failed: ENOSPC (No space left on device)")
        val m = nuevoVm(encolador = lleno)
        m.empezarCorreccion(dao.porLlave(llave)!!.id)
        esperar { m.estado.value.let { it.corrigiendo != null && !it.ocupado } }
        val foto = File(foto())
        m.alTomarFoto(foto.path)
        m.enviarCorreccion()
        esperar { m.estado.value.error != null }
        assertEquals(SIN_ESPACIO, m.estado.value.error)
        assertTrue("la foto sigue para reintentar", foto.isFile && m.estado.value.corrigiendo?.foto == foto.path)

        foto.delete()
        coEvery { lleno.corregirEvidencia(any(), any(), any(), any()) } coAnswers { encolador.corregirEvidencia(arg(0), arg(1), arg(2), arg(3)) }
        m.enviarCorreccion()
        esperar { m.estado.value.error.let { it != null && it != SIN_ESPACIO } }
        assertEquals("No se guardó. La foto ya no está en el celular. Tómala otra vez.", m.estado.value.error)
    }

    // Codex r2: una fila guardada por la 0.4.0 trae «Mis SIMs»; se lee el texto de hoy, que manda a «Mis ventas».
    @Test fun `la correccion sin sesion guardada antes manda a Mis ventas`() {
        val vieja = pieza(TipoPieza.EVIDENCIA, EstadoPieza.RECHAZADA, SubidorDeGracia.CORRECCION_SIN_SESION, "…volver a salir en «Mis SIMs» como «Revisar»…")
        assertEquals(SubidorDeGracia.TEXTO_CORRECCION_SIN_SESION, filaDe(vieja, yo(), true, emptySet()).texto)
        assertTrue(SubidorDeGracia.TEXTO_CORRECCION_SIN_SESION.contains("«Mis ventas»"))
    }

    @Test fun `quitar no toca lo que todavia puede subir`() = runBlocking {
        val llave = encolador.venta(quienSoy.generacion, VentaNueva("89521400002", BigDecimal("50"), false, "v1", emptyList(), "SIM 2"))
        val id = dao.porLlave(llave)!!.id
        val m = nuevoVm()
        m.quitar(id)
        delay(200)
        assertEquals(EstadoPieza.PENDIENTE, dao.porId(id)!!.estado)
    }

    @Test fun `una retenida no ofrece quitar`() {
        val f = filaDe(pieza(TipoPieza.VENTA, EstadoPieza.RETENIDA, code = "DESVINCULADO_CON_VENTA"), yo(EstadoDelCelular.DESVINCULADO), true, emptySet())
        assertEquals("En revisión de tu supervisor", f.texto)
        assertTrue(f.botones.isEmpty())
    }

    @Test fun `toda rechazada ofrece quitar ademas de su accion propia`() {
        val casos = listOf(
            pieza(TipoPieza.EVIDENCIA, EstadoPieza.RECHAZADA, "SALE_REJECTED", "Esta venta fue rechazada") to
                ("Tu supervisor rechazó esta venta" to listOf(Accion.QUITAR)),
            pieza(TipoPieza.EVIDENCIA, EstadoPieza.RECHAZADA, "INVALID_LINKING_NUMBER", "El número lleva 9 o 10 dígitos") to
                ("El número lleva 9 o 10 dígitos" to listOf(Accion.CORREGIR_EVIDENCIA, Accion.QUITAR)),
            pieza(TipoPieza.ENTRADA, EstadoPieza.RECHAZADA, "YA_TIENE_ENTRADA", "Ya tienes una entrada", """{"timeEntryId":"te1","venueId":"v1"}""") to
                ("Ya tienes una entrada" to listOf(Accion.USAR_ENTRADA, Accion.QUITAR)),
            pieza(TipoPieza.ENTRADA, EstadoPieza.RECHAZADA, "YA_TIENE_ENTRADA", "Ya tienes una entrada", """{"timeEntryId":"te1","venueId":"v2"}""") to
                ("Tu entrada abierta es de Norte: marca la salida ahí" to listOf(Accion.QUITAR)),
            pieza(TipoPieza.SALIDA, EstadoPieza.RECHAZADA, "SALIDA_SE_ENCIMA", "Se encima") to
                ("Se encima con otro turno. Tu supervisor lo revisa" to listOf(Accion.QUITAR)),
            pieza(TipoPieza.CUSTODIA_ACEPTAR, EstadoPieza.RECHAZADA, "ASIGNACION_CAMBIO", "x") to
                ("Te volvieron a asignar esta SIM: vuelve a decidir" to listOf(Accion.VOLVER_A_DECIDIR, Accion.QUITAR)),
            pieza(TipoPieza.VENTA, EstadoPieza.RECHAZADA, "ALGO_NUEVO_DEL_SERVIDOR", null) to
                ("No se pudo subir. Pídele a tu supervisor que lo revise." to listOf(Accion.QUITAR)),
        )
        casos.forEach { (p, esperado) ->
            val f = filaDe(p, yo(), true, emptySet())
            assertEquals(p.rechazoCode, esperado.first, f.texto)
            assertEquals(p.rechazoCode, esperado.second, acciones(f))
        }
    }

    // Hallado en el SAMSUNG (rediseño): la evidencia de una venta salía con el mismo título que su venta y cada SIM se veía
    // dos veces, como si se hubiera vendido dos veces.
    @Test fun `la foto y el numero de una venta no se titulan igual que la venta`() {
        val venta = filaDe(pieza(TipoPieza.VENTA, EstadoPieza.PENDIENTE).copy(resumen = "Venta de SIM 8952140000000000401"), yo(), true, emptySet())
        val evidencia = filaDe(pieza(TipoPieza.EVIDENCIA, EstadoPieza.PENDIENTE).copy(resumen = "Venta de SIM 8952140000000000401"), yo(), true, emptySet())
        assertEquals("Venta de SIM 8952140000000000401", venta.resumen)
        assertEquals("Foto y número · Venta de SIM 8952140000000000401", evidencia.resumen)
    }

    // Isaac (PlayTelecom, 20-nov): sin señal, la venta y su foto salían como dos renglones y parecía venta doble.
    @Test fun `una venta sin subir sale en una sola linea aunque traiga sus fotos`() {
        val venta = pieza(TipoPieza.VENTA, EstadoPieza.PENDIENTE).copy(id = 1, llave = "kv")
        val foto1 = pieza(TipoPieza.EVIDENCIA, EstadoPieza.PENDIENTE).copy(id = 2, llave = "kf1", dependeDe = "kv")
        val foto2 = pieza(TipoPieza.EVIDENCIA, EstadoPieza.PENDIENTE).copy(id = 3, llave = "kf2", dependeDe = "kv")
        assertEquals(listOf(1L), visiblesEnPendientes(listOf(venta, foto1, foto2)).map { it.id })
        // Su venta ya subió: la foto que sigue sola sí se ve (es lo único de esa venta que falta).
        assertEquals(listOf(2L), visiblesEnPendientes(listOf(foto1)).map { it.id })
        // Una foto que necesita algo de la persona no se esconde nunca.
        val rechazada = foto1.copy(estado = EstadoPieza.RECHAZADA, rechazoCode = "FOTO_NO_SUBIO")
        assertEquals(listOf(1L, 2L), visiblesEnPendientes(listOf(venta, rechazada)).map { it.id })
        // La salida que espera a su entrada sí sale aparte: son dos checadas.
        val entrada = pieza(TipoPieza.ENTRADA, EstadoPieza.PENDIENTE).copy(id = 4, llave = "ke")
        val salida = pieza(TipoPieza.SALIDA, EstadoPieza.PENDIENTE).copy(id = 5, llave = "ks", dependeDe = "ke")
        assertEquals(listOf(4L, 5L), visiblesEnPendientes(listOf(entrada, salida)).map { it.id })
    }

    @Test fun `los avisos se entienden y lo pendiente dice que espera`() {
        assertEquals(listOf(Accion.ENTENDIDO), acciones(filaDe(pieza(TipoPieza.EVIDENCIA, EstadoPieza.AVISO, "SALE_ALREADY_APPROVED", "Ya aprobada"), yo(), true, emptySet())))
        assertEquals(
            listOf(Accion.VOLVER_A_DECIDIR, Accion.ENTENDIDO),
            acciones(filaDe(pieza(TipoPieza.CUSTODIA_ACEPTAR, EstadoPieza.AVISO, "CUSTODIA_EN_PARTE", "1 de 2"), yo(), true, emptySet())),
        )
        val pendiente = pieza(TipoPieza.VENTA, EstadoPieza.PENDIENTE)
        assertEquals("Espera señal", filaDe(pendiente, yo(), false, emptySet()).texto)
        assertEquals("Se sube cuando entres a Norte", filaDe(pendiente.copy(venueId = "v2"), yo(), true, emptySet()).texto)
        assertEquals("Espera a su venta", filaDe(pieza(TipoPieza.EVIDENCIA, EstadoPieza.PENDIENTE).copy(dependeDe = "kv"), yo(), true, setOf("kv")).texto)
        assertTrue(filaDe(pendiente, yo(), true, emptySet()).botones.isEmpty())
        // DESCONOCIDO: nada sube por ninguna ruta; con o sin red, nunca se promete.
        val noSeSube = "No se puede subir: este celular ya no está registrado. Avísale a tu supervisor."
        assertEquals(noSeSube, filaDe(pendiente, yo(EstadoDelCelular.DESCONOCIDO), true, emptySet()).texto)
        assertEquals(noSeSube, filaDe(pendiente, yo(EstadoDelCelular.DESCONOCIDO), false, emptySet()).texto)
        assertEquals("Se sube para que tu supervisor lo revise", filaDe(pendiente, yo(EstadoDelCelular.DESVINCULADO), true, emptySet()).texto)
    }

    private companion object {
        const val SIN_ESPACIO = "No se guardó. El celular no tiene espacio: libera un poco y vuelve a intentar."
    }

    @Test fun `la comida dice a que espera y por que no se guardo`() {
        val inicio = pieza(TipoPieza.COMIDA_INICIO, EstadoPieza.PENDIENTE).copy(dependeDe = "e")
        val fin = pieza(TipoPieza.COMIDA_FIN, EstadoPieza.PENDIENTE).copy(dependeDe = "i")
        assertEquals("Espera a su entrada", filaDe(inicio, yo(), true, setOf("e")).texto)
        assertEquals("Espera a su inicio de comida", filaDe(fin, yo(), true, setOf("i")).texto)

        // La pieza pudo rehacerse horas después («Usar esa entrada»): manda la hora del toque, no la de la fila.
        fun rechazada(tocoA: String, tipo: String = TipoPieza.COMIDA_INICIO) = filaDe(
            pieza(tipo, EstadoPieza.RECHAZADA, "YA_TIENE_SALIDA", "del servidor", """{"clockOutTime":"2026-11-10T20:00:00.000Z"}""")
                .copy(creadaAt = java.time.Instant.parse("2026-11-10T23:00:00Z").toEpochMilli(), cuerpoJson = """{"ocurrioAt":"$tocoA"}"""),
            yo(), true, emptySet(),
        )
        assertEquals("Tu gerente ya revisó este turno: tu comida no se guardó.", rechazada("2026-11-10T18:00:00Z").texto)
        assertEquals("Ya habías marcado tu salida: tu comida no se guardó.", rechazada("2026-11-10T20:05:00Z").texto)
        assertEquals(
            "Tu gerente ya revisó este turno: la hora en que terminaste no se guardó.",
            rechazada("2026-11-10T18:30:00Z", TipoPieza.COMIDA_FIN).texto,
        )
        assertEquals(listOf(Accion.QUITAR), acciones(rechazada("2026-11-10T18:00:00Z")))
    }
}
