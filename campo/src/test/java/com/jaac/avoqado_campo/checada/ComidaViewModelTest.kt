package com.jaac.avoqado_campo.checada

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.jaac.avoqado_campo.cola.BaseDeCampo
import com.jaac.avoqado_campo.cola.ChecadaNueva
import com.jaac.avoqado_campo.cola.Disparador
import com.jaac.avoqado_campo.cola.Encolador
import com.jaac.avoqado_campo.cola.EstadoPieza
import com.jaac.avoqado_campo.cola.Pieza
import com.jaac.avoqado_campo.cola.PiezaDao
import com.jaac.avoqado_campo.cola.SecuenciaDeCaptura
import com.jaac.avoqado_campo.cola.TipoPieza
import com.jaac.avoqado_campo.copia.ConfigDeSucursal
import com.jaac.avoqado_campo.copia.Copia
import com.jaac.avoqado_campo.copia.RepositorioDeCopia
import com.jaac.avoqado_campo.identidad.AlmacenEnMemoria
import com.jaac.avoqado_campo.identidad.DatosDeActivacion
import com.jaac.avoqado_campo.identidad.QuienSoy
import com.jaac.avoqado_campo.identidad.RelojAnclado
import com.jaac.avoqado_campo.identidad.Sesion
import com.jaac.avoqado_campo.identidad.Sucursal
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComidaViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: BaseDeCampo
    private lateinit var dao: PiezaDao
    private val almacen = AlmacenEnMemoria()
    private val quienSoy = QuienSoy(almacen)
    private val inicio = 1_794_000_000_000L
    @Volatile private var ahora = inicio
    private lateinit var encolador: Encolador
    private val ubicacion = mockk<Ubicacion>()
    private val copia = mockk<RepositorioDeCopia>()
    private val laCopia = MutableStateFlow<Copia?>(null)
    private lateinit var vm: ComidaViewModel
    private val main = UnconfinedTestDispatcher()

    private fun copiaCon(registrarComida: Boolean?, bajadaAt: Long = System.currentTimeMillis()) = Copia(
        8, "v1", quienSoy.generacion, emptyList(),
        ConfigDeSucursal("SIM", "ICCID", false, false, false, false, false, false, true, registrarComida = registrarComida), bajadaAt,
    )

    @Before fun setUp() {
        Dispatchers.setMain(main)
        mockkObject(Disparador)
        every { Disparador.ahora(any()) } just runs
        db = Room.inMemoryDatabaseBuilder(context, BaseDeCampo::class.java).allowMainThreadQueries().build()
        dao = db.piezaDao()
        quienSoy.guardarActivacion(
            DatosDeActivacion("c1", "c".repeat(64), "s1", "Ana", Sesion("a", "r", "v1"), listOf(Sucursal("v1", "Centro", null))),
        )
        val reloj = RelojAnclado(almacen, ahoraDelCelular = { ahora }, transcurrido = { 0L }, arranque = { 1 })
        encolador = Encolador(dao, quienSoy, reloj, SecuenciaDeCaptura(almacen), File(context.filesDir, "cola"), env = "dev")
        laCopia.value = copiaCon(true)
        every { copia.copia } returns laCopia
        coEvery { copia.actualizar(any()) } returns true
        coEvery { ubicacion.leer(any()) } returns Ubicacion.Lectura(19.43, -99.13, 12f, falsa = false)
        abrir()
    }

    private fun abrir() {
        vm = ComidaViewModel(encolador, ubicacion, copia, dao, quienSoy, context)
        vm.viewModelScope.launch { vm.estado.collect {} } // la pantalla a la vista
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        db.close()
        unmockkObject(Disparador)
        Dispatchers.resetMain()
    }

    private fun checada() = ChecadaNueva("v1", null, null, null, null, null, "x")
    private fun entrar() = runBlocking { encolador.entrada(quienSoy.generacion, checada()) }
    private fun espera(que: (EstadoComida) -> Boolean) = runBlocking { withTimeout(5_000) { vm.estado.first(que) } }
    private fun pendiente() = espera { it.comida == Comida.Pendiente && !it.ocupado }
    private fun comidas(): List<Pieza> = runBlocking { dao.pendientesDeVer().first() }.filter { it.tipo in TipoPieza.COMIDAS }
    private fun pasa(ms: Long) { ahora += ms; main.scheduler.advanceTimeBy(1_001) }

    @Test fun `sin turno abierto o con el ajuste apagado no se ensena nada`() {
        main.scheduler.advanceTimeBy(1_001)
        assertNull(vm.estado.value.comida)
        entrar(); pendiente()
        for (valor in listOf(false, null)) { laCopia.value = copiaCon(valor); espera { it.comida == null }; laCopia.value = copiaCon(true); pendiente() }
        laCopia.value = copiaCon(true).copy(venueId = "v2") // la de otra sucursal no decide aquí
        espera { it.comida == null }
    }

    @Test fun `iniciar guarda la hora y la ubicacion, corre el reloj y a los 45 minutos se cierra sola`() {
        entrar(); pendiente()
        vm.iniciar()
        espera { it.comida == Comida.EnCurso(inicio) && !it.ocupado }
        val c = JsonParser.parseString(comidas().single().cuerpoJson).asJsonObject
        assertEquals(19.43, c["latitude"].asDouble, 0.0)
        pasa(754_000)
        assertEquals(inicio + 754_000, espera { it.ahoraMs == ahora }.ahoraMs)
        pasa(TOPE_DE_COMIDA_MS - 754_000)
        espera { it.comida == Comida.Registrada(inicio, inicio + TOPE_DE_COMIDA_MS) }
        assertEquals("nadie tocó «Terminar»", 1, comidas().size)
    }

    @Test fun `terminar deja la hora del toque`() {
        entrar(); pendiente()
        vm.iniciar(); espera { it.comida is Comida.EnCurso && !it.ocupado }
        pasa(42 * 60_000)
        vm.terminar()
        espera { it.comida == Comida.Registrada(inicio, inicio + 42 * 60_000) && !it.ocupado }
        assertEquals(listOf(TipoPieza.COMIDA_INICIO, TipoPieza.COMIDA_FIN), comidas().sortedBy { it.id }.map { it.tipo })
    }

    @Test fun `mientras busca el GPS ya esta en comida, y un doble toque deja una pieza`() {
        val gps = CompletableDeferred<Ubicacion.Lectura?>()
        coEvery { ubicacion.leer(any()) } coAnswers { gps.await() }
        entrar(); pendiente()
        vm.iniciar(); vm.iniciar()
        espera { it.comida is Comida.EnCurso && it.ocupado }
        assertEquals(EstadoPieza.APARTADA, comidas().single().estado)
        gps.complete(null)
        assertEquals("Se guardó sin ubicación", espera { !it.ocupado }.aviso)
        val p = comidas().single()
        assertEquals(EstadoPieza.PENDIENTE, p.estado)
        assertFalse(JsonParser.parseString(p.cuerpoJson).asJsonObject.has("latitude"))
    }

    @Test fun `apagan el ajuste a media comida - se puede terminar`() {
        entrar(); pendiente()
        vm.iniciar(); espera { it.comida is Comida.EnCurso && !it.ocupado }
        laCopia.value = copiaCon(false)
        pasa(60_000)
        espera { it.comida is Comida.EnCurso && it.ahoraMs == ahora }
        vm.terminar()
        espera { it.comida is Comida.Registrada && !it.ocupado }
        assertEquals(2, comidas().size)
    }

    @Test fun `marca su salida en plena comida - el Inicio ya no dice EN COMIDA`() {
        entrar(); pendiente()
        vm.iniciar(); espera { it.comida is Comida.EnCurso && !it.ocupado }
        runBlocking { encolador.salida(quienSoy.generacion, checada()) }
        espera { it.comida == null }
    }

    @Test fun `el reloj se corrige hacia atras a media comida - no se queda pegado en registrada`() {
        entrar(); pendiente()
        vm.iniciar(); espera { it.comida is Comida.EnCurso && !it.ocupado }
        pasa(-30_000)
        espera { it.comida is Comida.Registrada }
        pasa(31_000)
        espera { it.comida is Comida.EnCurso }
    }

    @Test fun `con el celular lleno lo dice y no inicia nada`() {
        val lleno = mockk<Encolador>()
        every { lleno.ahoraMs() } answers { ahora }
        coEvery { lleno.apartarComida(any(), any(), any()) } throws SQLiteFullException()
        entrar()
        vm.viewModelScope.cancel(); encolador = lleno; abrir()
        pendiente()
        vm.iniciar()
        val e = espera { it.error != null }
        assertEquals(true, e.error!!.startsWith("No se guardó tu comida."))
        assertEquals(Comida.Pendiente, e.comida)
    }

    @Test fun `al abrir la app baja la configuracion solo si la guardada ya es vieja`() {
        coVerify(exactly = 0) { copia.actualizar(any()) }
        vm.viewModelScope.cancel()
        laCopia.value = copiaCon(null, bajadaAt = System.currentTimeMillis() - 2 * 3_600_000)
        abrir()
        coVerify(exactly = 1) { copia.actualizar("v1") }
    }
}
