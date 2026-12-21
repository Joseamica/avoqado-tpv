package com.avoqado.cobropropio.motor

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.admision.PerfilMedido
import com.avoqado.cobropropio.admision.Perfiles
import com.avoqado.cobropropio.blumon.CatalogoDeRechazos
import com.avoqado.cobropropio.blumon.ClienteBlumon
import com.avoqado.cobropropio.blumon.CobroQuePierdeLaRespuesta
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.blumon.CuerpoDeBlumon
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.libreta.ContadorEntity
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import com.avoqado.cobropropio.libreta.LibretaDatabase
import com.avoqado.cobropropio.red.Endpoints
import com.avoqado.cobropropio.red.EnvioUnico
import com.avoqado.cobropropio.red.LimitesDelEnvio
import com.avoqado.cobropropio.red.Respuesta
import com.avoqado.cobropropio.servidor.CredencialDelServidor
import com.avoqado.cobropropio.servidor.ReversoDelServidorHttp
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.CertificatePinner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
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

/** El DAO de la base ajena: el de la libreta, con un nombre propio para que Room no repita `LibretaDao_Impl`. */
@Dao
interface DaoDeLaBaseAjena : LibretaDao

/** Una base que NO es la de la libreta: trae sus dos tablas, como la base de la app. */
@Database(entities = [IntentoEntity::class, ContadorEntity::class], version = 1, exportSchema = false)
abstract class BaseAjenaDePrueba : RoomDatabase() {
    abstract fun dao(): DaoDeLaBaseAjena
}

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class FabricaTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val identidad = Identidad("COMERCIO DE PRUEBA", "9001", "0000000000", "90001", "A910S", "1", Ambiente.SANDBOX)
    private val lector = object : LectorDeTarjeta {
        override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long) = ResultadoDeLectura.Vencida(CierreDelLector.ACREDITADO)
        override fun soltar(folio: AttemptId) = CierreDelLector.NO_SE_ABRIO
    }
    private val red = object : Red {
        override fun hayRed() = true
    }
    private val jwt = object : CredencialDelServidor {
        override fun vigente(): String? = null
        override suspend fun renovar(rechazado: String, espera: Duration): String? = null
    }

    private fun pinesDe(host: String) =
        CertificatePinner.Builder().add(host, "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=").build()

    private fun crear(
        contexto: Context = context,
        ambiente: Ambiente = Ambiente.SANDBOX,
        url: String = "https://api.ejemplo.invalid/",
        pinner: CertificatePinner? = null,
        libreta: Libreta? = null,
        abrirChipMastercard: Boolean = false,
        formaDelSobre: ((AttemptId, String) -> Unit)? = null,
        perderLaRespuesta: (() -> Boolean)? = null,
    ) = crearMotorDeCobro(
        contexto, identidad.copy(ambiente = ambiente), lector, red, CredencialDelCliente("usuario-de-prueba", "clave-de-prueba"),
        url, jwt, pinner, SecretKeySpec(ByteArray(32) { 5 }, "HmacSHA256"), libreta, abrirChipMastercard, formaDelSobre,
        perderLaRespuesta,
    )

    @After fun cerrar() = Libreta.abrir(context).cerrar()

    @Test fun `la fabrica arma el motor con la pila de produccion`() {
        val m = crear()
        assertEquals(Relojes(), m.relojes)
        assertSame(CatalogoDeRechazos.BLUMON, m.catalogo)
        assertSame(Libreta.abrir(context), m.libreta)
        assertTrue(m.blumon is ClienteBlumon)
        assertTrue(m.cola.campo("servidor") is ReversoDelServidorHttp) // bloque S: el SERVIDOR sólo lo usa la cola
    }

    /** Bloque 2: el chip se abre sólo con el parámetro, en las dos fábricas. */
    @Test fun `ab0 crearMotorDeCobro sin el parametro deja perfiles igual a MEDIDOS y con el parametro agrega el de chip`() {
        fun paraPruebas(abrir: Boolean?): MotorDeCobro {
            val libreta = Libreta.abrir(context)
            val fondo = CoroutineScope(Job())
            val url = "https://localhost:1/"
            return if (abrir == null) crearMotorDeCobroParaPruebas(lector, red, libreta, url, url, { 0L }, { Instant.EPOCH }, fondo)
            else crearMotorDeCobroParaPruebas(lector, red, libreta, url, url, { 0L }, { Instant.EPOCH }, fondo, abrirChipMastercard = abrir)
        }
        val conChip = Perfiles.MEDIDOS + Perfiles.PERFIL_MC_CHIP
        val casos = listOf<Pair<() -> MotorDeCobro, List<PerfilMedido>>>(
            { crear() } to Perfiles.MEDIDOS,
            { crear(abrirChipMastercard = true) } to conChip,
            { paraPruebas(null) } to Perfiles.MEDIDOS,
            { paraPruebas(true) } to conChip,
        )
        for ((fabrica, perfiles) in casos) {
            assertEquals(perfiles, fabrica().perfiles)
            Libreta.abrir(context).cerrar() // una fábrica por libreta
        }
    }

    /** Lo del laboratorio llega a lo que se arma sólo si se pasa; sin pasarlo, el camino del envío es el de siempre. */
    @Test fun `p16e la fabrica arma lo del laboratorio solo si se lo pasan`() {
        val deLaApp = crear()
        assertTrue(deLaApp.blumon is ClienteBlumon)
        assertNull(deLaApp.campo("formaDelSobre"))
        val sinGancho = EnvioUnico(Endpoints.SANDBOX) { 0L }.ganchoDelVaciado.javaClass
        assertSame(sinGancho, (deLaApp.blumon.campo("envio") as EnvioUnico).ganchoDelVaciado.javaClass)
        Libreta.abrir(context).cerrar()

        val aviso: (AttemptId, String) -> Unit = { _, _ -> }
        val delLaboratorio = crear(formaDelSobre = aviso, perderLaRespuesta = { true })
        assertTrue(delLaboratorio.blumon is CobroQuePierdeLaRespuesta)
        assertSame(aviso, delLaboratorio.campo("formaDelSobre"))
    }

    // ───────────── La respuesta perdida a propósito (laboratorio) ─────────────

    private class Venta(val final: EventoDeCobro, val fila: IntentoEntity, val pedidas: Map<String, Int>)

    /**
     * Una venta con la pila real contra el Blumon simulado por HTTPS, con su propia libreta y un lector que sí lee. Siempre el mismo importe, que el
     * simulador aprueba. [antes] corre con el motor recién recuperado.
     */
    private fun vender(perder: (() -> Boolean)?, antes: suspend (MotorDeCobro, BlumonDePrueba) -> Unit = { _, _ -> }): Venta = runBlocking {
        val queLee = object : LectorDeTarjeta {
            override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long) =
                ResultadoDeLectura.Leida(LecturasDePrueba.mastercardCelularVenta(importeCentavos), CierreDelLector.ACREDITADO)
            override fun soltar(folio: AttemptId) = CierreDelLector.ACREDITADO
        }
        val ahora = { System.nanoTime() / 1_000_000 }
        val db = LibretaDatabase.constructor(context, File(carpeta.root, "${UUID.randomUUID()}.db")).build()
        val libreta = Libreta.sobreParaPruebas(db, db.dao(), ahora, Instant::now, "p1", { _, _ -> }, {})
        val fondo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            BlumonDePrueba().use { blumon ->
                val motor = crearMotorDeCobroParaPruebas(
                    queLee, red, libreta, blumon.url, "http://127.0.0.1:1/", ahora, Instant::now, fondo, perderLaRespuesta = perder,
                )
                motor.recuperar()
                antes(motor, blumon)
                val s = SolicitudDeVenta(AttemptId.nuevo(), "venue-de-prueba", 2_500, Origen.LOCAL_SIN_SOLICITUD, ahora())
                val final = motor.cobrar(s, Toque(s.id, s.tocadoEn)).toList().last()
                val fila = withContext(Dispatchers.IO) { libreta.buscar(s.id)!! }
                Venta(final, fila, blumon.simulador.registro.value.groupingBy { it.ruta }.eachCount())
            }
        } finally {
            fondo.coroutineContext.job.cancelAndJoin() // el reporte al SERVIDOR sigue en `fondo`: que no toque una base cerrada
            db.close()
        }
    }

    /** El banco recibió el cobro completo: se deshace, y nunca dice que no salió. El simulador contesta `REVERSADA`. */
    @Test(timeout = 60_000) fun `p16a con la respuesta perdida la venta sale y se reversa, nunca NO_SALIO`() {
        val v = vender(perder = { true })
        assertEquals(EventoDeCobro.NoSeCobro, v.final)
        assertEquals(EstadoDelIntento.NO_SE_COBRO, v.fila.estado)
        assertEquals(EstadoDelReverso.CONFIRMADO, v.fila.reverso)
        assertEquals("el cobro llegó una vez", 1, v.pedidas[BlumonSimuladoDispatcher.VENTA])
        assertEquals("un reverso", 1, v.pedidas[BlumonSimuladoDispatcher.REVERSO])
    }

    @Test(timeout = 60_000) fun `p16b sin perderLaRespuesta la misma venta se aprueba`() {
        for (perder in listOf(null, { false })) {
            val v = vender(perder)
            assertTrue("${v.final}", v.final is EventoDeCobro.Aprobado)
            assertEquals(EstadoDelIntento.APROBADO, v.fila.estado)
            assertEquals(1, v.pedidas[BlumonSimuladoDispatcher.VENTA])
            assertNull(v.pedidas[BlumonSimuladoDispatcher.REVERSO])
        }
    }

    @Test(timeout = 60_000) fun `p16c el token, las llaves y el reverso nunca pierden su respuesta`() {
        val sesion = listOf(
            BlumonSimuladoDispatcher.TOKEN, BlumonSimuladoDispatcher.INIT, BlumonSimuladoDispatcher.LLAVE, BlumonSimuladoDispatcher.LLAVES_DUKPT,
        )
        var preguntas = 0
        val v = vender(perder = { preguntas++; true }) { motor, blumon ->
            motor.calentar()
            assertEquals("la sesión completa, sin preguntar si se pierde", sesion, blumon.simulador.registro.value.map { it.ruta })
            assertEquals(0, preguntas)
        }
        assertEquals("sólo pregunta el cobro", 1, preguntas)
        for (ruta in sesion) assertEquals("$ruta: la sesión sirvió, no se volvió a pedir", 1, v.pedidas[ruta])
        assertEquals("el reverso se leyó a la primera", 1, v.pedidas[BlumonSimuladoDispatcher.REVERSO])
        assertEquals(EstadoDelReverso.CONFIRMADO, v.fila.reverso)
    }

    /** Sólo se tira una respuesta que llegó, y sólo si se pide: un cobro que no salió pasa igual. */
    @Test fun `p16d solo se tira la respuesta que llego y solo si se pide`() = runBlocking {
        val real = BlumonDelDueno()
        val sesion = real.iniciarSesion(Duration.ZERO)!!
        val cuerpo = CuerpoDeBlumon.desde(JsonObject().apply { addProperty("reference", "x") })
        suspend fun cobrar(perder: Boolean) = CobroQuePierdeLaRespuesta(real) { perder }.cobrar(sesion, cuerpo, Duration.ZERO, LimitesDelEnvio(0, 0, 0))
        val llego = Respuesta.Http(200, "{}", true)
        real.venta = { llego }
        assertEquals(Respuesta.SinRespuesta("RED", true), cobrar(perder = true))
        assertSame(llego, cobrar(perder = false))
        real.venta = { Respuesta.NoEnviada }
        assertSame(Respuesta.NoEnviada, cobrar(perder = true))
    }

    /** Un campo privado de lo armado. Sólo pruebas: así se ve lo que la fábrica ARMA sin abrir nada en producción. */
    private fun Any.campo(nombre: String): Any? = javaClass.getDeclaredField(nombre).apply { isAccessible = true }.get(this)

    /**
     * C2 (Codex b1 r1, + m4 de la revisión final): lo que la fábrica ARMA, en los dos ambientes. El cliente de Blumon (y su
     * envío) lleva los endpoints de ESE ambiente y la MISMA identidad que el motor; el cliente del SERVIDOR, los pines que se
     * pasaron. Reemplaza a la prueba suelta de `endpointsDe`, que llamaba a la función aparte y no veía lo armado.
     */
    @Test fun `la fabrica arma blumon y el servidor con lo de su ambiente`() {
        for ((ambiente, esperados) in listOf(Ambiente.SANDBOX to Endpoints.SANDBOX, Ambiente.PRODUCCION to Endpoints.PRODUCCION)) {
            val pines = pinesDe("api.ejemplo.invalid")
            val m = crear(ambiente = ambiente, pinner = pines)
            val blumon = m.blumon as ClienteBlumon
            assertEquals(ambiente.name, esperados, blumon.campo("endpoints"))
            assertEquals(ambiente.name, esperados, blumon.campo("envio")!!.campo("endpoints"))
            val delMotor = m.campo("identidad") as Identidad
            assertEquals(ambiente, delMotor.ambiente)
            assertSame("la misma identidad en el motor y en Blumon", delMotor, blumon.campo("identidad"))
            assertEquals(ambiente.name, pines.pins, (m.cola.campo("servidor") as ReversoDelServidorHttp).cliente.certificatePinner.pins)
            Libreta.abrir(context).cerrar() // una fábrica por proceso: la siguiente vuelta abre otra libreta
        }
    }

    /** C2: lo que la fábrica rechaza no llega a la libreta: cero accesos a la base o a su directorio. */
    @Test fun `una url rechazada no abre la libreta`() {
        var accesos = 0
        val contando = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = context.applicationContext.also { accesos++ }
            override fun getNoBackupFilesDir(): File = context.noBackupFilesDir.also { accesos++ }
            override fun getDatabasePath(name: String): File = context.getDatabasePath(name).also { accesos++ }
        }
        assertThrows(IllegalArgumentException::class.java) {
            crear(contexto = contando, ambiente = Ambiente.PRODUCCION, url = "http://api.ejemplo.invalid/")
        }
        assertThrows(IllegalArgumentException::class.java) { crear(contexto = contando, pinner = pinesDe("otro.ejemplo.invalid")) }
        assertThrows(IllegalArgumentException::class.java) {
            crear(contexto = contando, url = "http://api.ejemplo.invalid/", pinner = pinesDe("api.ejemplo.invalid"))
        }
        assertEquals("ninguna rechazada tocó la base", 0, accesos)
        crear(contexto = contando)
        assertTrue("la que sí se arma abre la libreta por ese contexto", accesos > 0)
    }

    /**
     * Revisión M3 de la tarea 3 (la costura de la tarea 5): la libreta que llega ([Libreta.sobre], en la base de la app) es la
     * del motor y la de su cola, y la fábrica no abre `cobro_propio.db`: cero accesos a la base o a su directorio, como en C2.
     */
    @Test fun `la fabrica usa la libreta que recibe y no abre la suya`() {
        val base = Room.inMemoryDatabaseBuilder(context, BaseAjenaDePrueba::class.java).allowMainThreadQueries().build()
        try {
            val x = Libreta.sobre(base, base.dao())
            var accesos = 0
            val contando = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = context.applicationContext.also { accesos++ }
                override fun getNoBackupFilesDir(): File = context.noBackupFilesDir.also { accesos++ }
                override fun getDatabasePath(name: String): File = context.getDatabasePath(name).also { accesos++ }
            }
            val m = crear(contexto = contando, libreta = x)
            assertSame(x, m.libreta)
            assertSame("la cola escribe en la misma libreta", x, m.cola.campo("libreta"))
            assertEquals("no abrió cobro_propio.db", 0, accesos)
        } finally {
            base.close()
        }
    }

    // Task 17 fix 1: vuelve de LibretaAlTerminarTest sin el gancho. `sobre` no es dueña de la base de la app.
    @Test fun `sobre no cierra la base ajena`() {
        val base = Room.inMemoryDatabaseBuilder(context, BaseAjenaDePrueba::class.java).allowMainThreadQueries().build()
        try {
            val l = Libreta.sobre(base, base.dao())
            val v = IntentoEntity(
                attemptId = AttemptId.nuevo().valor, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 12_300,
                vinculado = true, posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "fase3",
                origen = Origen.VINCULADO_AL_POS,
            )
            assertTrue(l.anotar(v))
            l.cerrar()
            assertTrue("la base de la app sigue abierta", base.isOpen)
            assertEquals(EstadoDelIntento.ANOTADO, base.dao().buscar(v.attemptId)!!.estado)
        } finally {
            base.close()
        }
    }

    /**
     * D6 (Codex r1 #8, r2 #8): https en producción; pines opcionales, pero si vienen, de ESE host y sobre https; lo inválido truena
     * ANTES de armar.
     */
    @Test fun `la fabrica exige https en produccion y pines del host si los trae`() {
        assertThrows(IllegalArgumentException::class.java) { crear(ambiente = Ambiente.PRODUCCION, url = "http://api.ejemplo.invalid/") }
        assertThrows(IllegalArgumentException::class.java) { crear(pinner = pinesDe("otro.ejemplo.invalid")) }
        assertThrows(IllegalArgumentException::class.java) { crear(url = "http://api.ejemplo.invalid/", pinner = pinesDe("api.ejemplo.invalid")) }
        crear(ambiente = Ambiente.PRODUCCION, pinner = pinesDe("api.ejemplo.invalid")) // las fallidas no armaron un motor
    }

    /** Revisión de la tarea 6: una identidad sin forma truena sin tomar el dueño; el reintento correcto arma el motor. */
    @Test fun `una identidad sin forma no toma el dueno de la libreta`() {
        assertThrows(IllegalArgumentException::class.java) {
            crearMotorDeCobro(
                context, identidad.copy(posId = "X"), lector, red, CredencialDelCliente("usuario-de-prueba", "clave-de-prueba"),
                "https://api.ejemplo.invalid/", jwt, null, SecretKeySpec(ByteArray(32) { 5 }, "HmacSHA256"),
            )
        }
        crear()
    }

    @Test fun `en sandbox acepta http y sin pines`() {
        crear(url = "http://127.0.0.1:3000/", pinner = null)
    }

    /** Codex r1 #7: otro `Context` (otro directorio) no abre otra libreta: la fábrica resuelve con `applicationContext`. */
    @Test fun `un segundo motor en el mismo proceso truena aunque llegue otro contexto`() {
        crear()
        assertThrows(IllegalStateException::class.java) { crear() }
        val otroDirectorio = carpeta.newFolder("otro")
        val otro = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = otroDirectorio
            override fun getApplicationContext(): Context = context.applicationContext
        }
        assertThrows(IllegalStateException::class.java) { crear(contexto = otro) }
    }
}
