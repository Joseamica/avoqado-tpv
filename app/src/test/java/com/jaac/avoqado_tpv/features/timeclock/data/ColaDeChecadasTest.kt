package com.jaac.avoqado_tpv.features.timeclock.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.firebase.UnreadablePhotoException
import com.jaac.avoqado_tpv.core.data.firebase.VerificationUploadManager
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.location.LocationResult
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.ConnectivityObserver
import com.jaac.avoqado_tpv.core.util.NetworkStatus
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadaPendienteEntity
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadasPendientesDao
import com.jaac.avoqado_tpv.features.timeclock.data.local.ENTRADA
import com.jaac.avoqado_tpv.features.timeclock.data.local.SALIDA
import com.jaac.avoqado_tpv.features.timeclock.data.remote.ChecadaDto
import com.jaac.avoqado_tpv.features.timeclock.data.remote.ChecadorApi
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime

/** hz:47a60776:D2 — la entrada y la salida se guardan en la terminal antes de tocar la red y suben solas, contra Room de verdad. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class ColaDeChecadasTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AvoqadoDatabase
    private val dao get() = db.checadasPendientesDao()

    private val hay = MutableStateFlow<NetworkStatus>(NetworkStatus.Available)
    private val red = mockk<ConnectivityObserver> {
        every { observe() } returns hay
        every { getCurrentNetworkStatus() } answers { hay.value }
    }
    private val conexion = ConnectionStateManager()
    private val guardado = mockk<SecureStorage>(relaxed = true) { every { getVenueTimezone() } returns null }
    private val subidor = mockk<VerificationUploadManager>()

    /** Lo que llegó al SERVIDOR, y qué contesta a cada una. */
    private val llegaron = mutableListOf<ChecadaDto>()
    private var contesta: suspend (ChecadaDto) -> Response<ResponseBody> = { si(it) }
    private val api = object : ChecadorApi {
        override suspend fun registrar(venueId: String, checada: ChecadaDto): Response<ResponseBody> {
            if (hay.value == NetworkStatus.Unavailable) throw IOException("Unable to resolve host")
            llegaron += checada
            return contesta(checada)
        }
    }

    /** 28-dic, 9:00 a. m. en México. */
    private val alas9 = Instant.parse("2026-12-28T15:00:00Z").toEpochMilli()
    private var corrido = 0L // cuánto movieron la hora a mano
    private var arranque = 1
    private var llaves = 0

    @Before fun abrir() {
        VenueTimeZone.invalidateCache()
        // En el mismo hilo: con el reloj de las pruebas, los 12 s de espera no se adelantan a la base.
        db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries()
            .setQueryExecutor(Runnable::run).setTransactionExecutor(Runnable::run).build()
    }

    @After fun cerrar() { db.close(); File(context.filesDir, "checadas").deleteRecursively(); VenueTimeZone.invalidateCache() }

    // ───────────── Con internet ─────────────

    @Test fun `con internet queda registrada y no deja nada en la terminal`() = prueba {
        assertThat(cola().checar(entrada())).isEqualTo(Checada.Registrada)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(db.cachedTimeEntryDao().leer("v1", "ana")?.entryId).isEqualTo("turno-k1")
        assertThat(llegaron.single().run { listOf(tipo, llave, firma, ocurrioAt, edadMs) })
            .isEqualTo(listOf(ENTRADA, "k1", "firma-ana", "2026-12-28T15:00:00Z", 0L))
    }

    @Test fun `la salida borra el turno que recordaba la terminal`() = prueba {
        val cola = cola()
        cola.checar(entrada())
        assertThat(cola.checar(salida().copy(timeEntryId = "turno-k1"))).isEqualTo(Checada.Registrada)
        assertThat(db.cachedTimeEntryDao().leer("v1", "ana")).isNull()
    }

    @Test fun `P1 una salida que llego a un turno ya cerrado lo dice, y su aviso se queda hasta que se lea`() = prueba {
        contesta = { yaCerrado(it) }
        val cola = cola()
        val r = cola.checar(salida().copy(timeEntryId = "t0")) as Checada.ConAviso
        assertThat(r.aviso.texto.plano()).isEqualTo("Ese turno ya se cerró a las 8:30 a. m. Tu salida de las 9:00 a. m. quedó anotada para tu gerente.")
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.aviso).isEqualTo(r.aviso)
        assertThat(cola.asistencia("v1", "beto") { SIN_TURNO }.aviso).isNull()
        cola.quitar(r.aviso.llave)
        runCurrent()
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    @Test fun `P1 si esa salida subio de fondo, su persona lo lee despues, con el dia, y nada la borra sola`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(salida().copy(timeEntryId = "t0"))
        contesta = { yaCerrado(it) }
        hay.value = NetworkStatus.Available
        runCurrent()
        val a = cola.asistencia("v1", "ana") { SIN_TURNO }
        assertThat(a.porEnviar).isFalse()
        assertThat(a.aviso).isNotNull()
        advanceTimeBy(24 * 3_600_000L)
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.aviso!!.texto.plano().replace("dic.", "dic")) // la JVM abrevia con punto; Android, sin él
            .isEqualTo("Ese turno ya se cerró el 28 dic a las 8:30 a. m. Tu salida del 28 dic a las 9:00 a. m. quedó anotada para tu gerente.")
        corrido = 60 * 24 * 3_600_000L // vuelve de vacaciones
        advanceTimeBy(61_000)
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.aviso?.llave).isEqualTo(a.aviso!!.llave)
        assertThat(llegaron).hasSize(1)
    }

    // ───────────── Sin internet ─────────────

    @Test fun `P1 sin internet se guarda, la persona ya esta trabajando, y sube sola con la hora del toque`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        assertThat(cola.checar(entrada())).isEqualTo(Checada.Guardada(sinRed = true))
        assertThat(currentTime).isLessThan(1_000L) // no la tuvo esperando
        val a = cola.asistencia("v1", "ana") { SIN_RED }
        assertThat(listOf(a.sinConexion, a.porEnviar)).containsExactly(true, true)
        val turno = a.turno!!
        assertThat(turno.id).isEqualTo("local:k1")
        assertThat(turno.clockInTime).isEqualTo(LocalDateTime.of(2026, 12, 28, 9, 0))

        advanceTimeBy(3_600_000)
        corrido = 5 * 3_600_000L // alguien le movió la hora a la terminal
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(llegaron.single().edadMs).isEqualTo(3_600_000L)
        assertThat(llegaron.single().ocurrioAt).isEqualTo("2026-12-28T15:00:00Z")
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.porEnviar).isFalse()
    }

    @Test fun `P1 si la app muere o la terminal se reinicia, la checada sigue ahi y sube al volver`() = prueba {
        hay.value = NetworkStatus.Unavailable
        cola().checar(entrada())
        arranque = 2
        hay.value = NetworkStatus.Available
        cola().start()
        runCurrent()
        assertThat(llegaron.single().llave).isEqualTo("k1")
        assertThat(llegaron.single().edadMs).isNull() // el reloj que nadie mueve empezó de cero: manda la hora del toque
    }

    @Test fun `P1 entrada y salida sin internet suben en orden y la salida nombra a su entrada`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        cola.checar(salida().queCierra(cola.asistencia("v1", "ana") { SIN_RED }.turno!!.id))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()

        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(llegaron.map { Triple(it.llave, it.timeEntryId, it.llaveEntrada) })
            .containsExactly(Triple("k1", null, null), Triple("k2", null, "k1")).inOrder()
        assertThat(db.cachedTimeEntryDao().leer("v1", "ana")).isNull()
    }

    @Test fun `P1 se pierde la respuesta — vuelve a mandar la MISMA llave`() = prueba {
        val cola = cola().also { it.start() }
        contesta = { throw IOException("se cortó después de mandarla") }
        assertThat(cola.checar(entrada())).isEqualTo(Checada.Guardada(sinRed = false))
        contesta = { si(it, """, "repetida": true""") }
        advanceTimeBy(121_000)
        assertThat(llegaron.map { it.llave }.distinct()).containsExactly("k1")
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    /** PAX, 29-dic: la SIM entró un segundo antes que el WiFi, no llegaba al SERVIDOR, y la checada esperó 2 min 34 s con el internet bueno. */
    @Test fun `P1 en cuanto Avoqado vuelve a contestar sube, sin esperar su reintento`() = prueba {
        contesta = { throw IOException("Connection refused") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        advanceTimeBy(10 * 60_000)
        conexion.updateState(hasInternet = true, hasServer = false)
        runCurrent()
        contesta = { si(it) }
        conexion.updateState(hasInternet = true, hasServer = true)
        runCurrent()
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    @Test fun `P1 con el SERVIDOR colgado la persona espera 12 s y se va`() = prueba {
        contesta = { awaitCancellation() }
        assertThat(cola().checar(entrada())).isEqualTo(Checada.Guardada(sinRed = false))
        assertThat(currentTime).isEqualTo(PLAZO_ENFRENTE_MS)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(1)
    }

    @Test fun `un 500, el portal del WiFi o pedir actualizar no dicen que paso — sigue guardada`() = prueba {
        for (r in listOf(no(500, """{"message":"boom"}"""), no(403, "<html>"), no(426, """{"code":"UPDATE_REQUIRED","message":"x"}"""), Response.success("<html>".toResponseBody()))) {
            contesta = { r }
            val c = entrada()
            assertWithMessage("${r.code()}").that(cola().checar(c)).isEqualTo(Checada.Guardada(sinRed = false))
            assertThat(dao.porLlave(c.llave)?.primerChoqueEn).isNull()
            dao.borrar(c.llave)
        }
    }

    /** Codex r3 #6: decía «no se pudo guardar», y al repetirla borraba la foto de la que sí quedó. */
    @Test fun `P1 una checada ya guardada no se da por perdida si despues no se puede leer`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val noSeLee = object : ChecadasPendientesDao by dao {
            override suspend fun porLlave(llave: String) = throw IOException("disk I/O error")
        }
        assertThat(cola(noSeLee).checar(entrada().copy(fotoPersona = foto()))).isEqualTo(Checada.Guardada(sinRed = true))
        assertThat(File(dao.pendientesDe("ana").single().fotoPersona!!).exists()).isTrue()

        // Codex r4 #3: tampoco dice «se manda sola» de una que el SERVIDOR ya rechazó.
        hay.value = NetworkStatus.Available
        contesta = { no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        assertThat(cola(noSeLee).checar(entrada("beto"))).isInstanceOf(Checada.ConAviso::class.java)
    }

    @Test fun `P1 si no se pudo guardar en la terminal, no manda nada y lo dice`() = prueba {
        val roto = object : ChecadasPendientesDao by dao {
            override suspend fun guardar(checada: ChecadaPendienteEntity) = throw IOException("disk I/O error")
        }
        assertThat(runCatching { cola(roto).checar(entrada().copy(fotoPersona = foto())) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        runCurrent()
        assertThat(llegaron).isEmpty()
        assertThat(File(context.filesDir, "checadas").listFiles().orEmpty()).isEmpty()
    }

    // ───────────── El SERVIDOR dice que no ─────────────

    @Test fun `con la persona enfrente se lo dice, y al quitarla ya no se reintenta`() = prueba {
        contesta = { no(409, """{"code":"YA_TIENE_SALIDA","message":"Ya tienes una salida."}""") }
        val cola = cola()
        val r = cola.checar(salida().copy(timeEntryId = "t0")) as Checada.ConAviso
        assertThat(r.aviso.texto.plano()).isEqualTo("Tu salida de las 9:00 a. m. no se registró. Ya tienes una salida.")
        cola.quitar(r.aviso.llave)
        runCurrent()
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    @Test fun `P1 rechazada cuando ya no hay nadie — queda para su persona y no detiene lo demas`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        cola.checar(entrada("beto"))
        contesta = { if (it.firma == "firma-ana") no(409, """{"code":"PERSONA_DADA_DE_BAJA","message":"Ya no trabajaba aquí."}""") else si(it) }
        hay.value = NetworkStatus.Available
        runCurrent()
        val ana = cola.asistencia("v1", "ana") { SIN_RED }
        assertThat(ana.aviso!!.texto).endsWith("no se registró. Ya no trabajaba aquí.")
        assertThat(ana.turno).isNull()
        val beto = cola.asistencia("v1", "beto") { SIN_RED }
        assertThat(beto.aviso).isNull()
        assertThat(beto.turno?.id).isEqualTo("turno-k2")
    }

    @Test fun `una que choca se reintenta 48 h y luego la ve su persona`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        contesta = { no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.aviso).isNull()
        advanceTimeBy(PLAZO_DE_UN_CHOQUE_MS + 16 * 60_000)
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.aviso!!.texto).endsWith("no se registró. Ya tienes una entrada abierta.")
    }

    /** Codex r1 #1: entró en la tablet, repitió la entrada aquí sin internet y su única salida nombraba a esa entrada que nunca existió. */
    @Test fun `P1 cuando la entrada de mas pasa a revision, su salida sube sin nombrarla y cierra el turno bueno`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        cola.checar(salida().copy(llaveEntrada = "k1"))
        contesta = {
            when {
                it.tipo == ENTRADA -> no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""")
                it.llaveEntrada != null -> no(404, """{"code":"ENTRADA_NO_ENCONTRADA","message":"No encontramos esa entrada."}""")
                else -> si(it)
            }
        }
        hay.value = NetworkStatus.Available
        advanceTimeBy(PLAZO_DE_UN_CHOQUE_MS + 32 * 60_000)
        assertThat(llegaron.last { it.tipo == SALIDA }.run { listOf(llave, timeEntryId, llaveEntrada) }).isEqualTo(listOf("k2", null, null))
        assertThat(dao.pendientesDe("ana")).isEmpty()
    }

    /** Codex r2 #1: esa misma salida deja de verse mientras su entrada choca; la persona leía «Trabajando» y volvía a salir más tarde. */
    @Test fun `P1 la salida que la persona ya marco cuenta en la pantalla aunque su entrada haya chocado`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        advanceTimeBy(8 * 3_600_000L)
        cola.checar(salida().copy(llaveEntrada = "k1"))
        contesta = { no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(cola.asistencia("v1", "ana") { con(turno("tablet", 8)) }.run { listOf(turno, porEnviar) }).isEqualTo(listOf(null, true))
        // Si después volvió a entrar en la tablet, ese turno sí se ve.
        assertThat(cola.asistencia("v1", "ana") { con(turno("tablet", 18)) }.turno?.id).isEqualTo("tablet")
    }

    /** Codex r2 #2 */
    @Test fun `P1 lo que ya se le dijo a la persona no se vuelve a mandar aunque salga con la flecha`() = prueba {
        val cola = cola().also { it.start() }
        contesta = { no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        val r = cola.checar(entrada()) as Checada.ConAviso
        contesta = { si(it) }
        advanceTimeBy(3 * 3_600_000L)
        assertThat(llegaron).hasSize(1)
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.aviso).isEqualTo(r.aviso)
    }

    /** Codex r2 #2, el otro lado: si la persona ya se fue leyendo «Guardada», nadie le dijo que no. */
    @Test fun `P1 el rechazo que llega cuando la persona ya se fue si se reintenta`() = prueba {
        val cola = cola().also { it.start() }
        contesta = { delay(PLAZO_ENFRENTE_MS + 5_000); no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        assertThat(cola.checar(entrada())).isEqualTo(Checada.Guardada(sinRed = false))
        contesta = { si(it) }
        advanceTimeBy(10 * 60_000)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    /** Codex r3 #1: los 12 s se acaban mientras se escribe ese «no». Se le dice o se vuelve a mandar, nunca «se manda sola» sin mandarla. */
    @Test fun `P1 un rechazo que llega justo al vencer la espera se le dice a la persona`() = prueba {
        val discoLento = object : ChecadasPendientesDao by dao {
            override suspend fun aRevision(llave: String, codigo: String, mensaje: String) { delay(2_000); dao.aRevision(llave, codigo, mensaje) }
        }
        contesta = { delay(PLAZO_ENFRENTE_MS - 1_000); no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        assertThat(cola(discoLento).checar(entrada())).isInstanceOf(Checada.ConAviso::class.java)
    }

    /** Codex r4 #4: la fila ya existe y la pantalla todavía no regresa de guardarla; el pulso la encuentra y la manda. */
    @Test fun `P1 si el pulso manda la checada antes de que la pantalla empiece a esperar, la persona lee como quedo`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val seTarda = object : ChecadasPendientesDao by dao {
            override suspend fun guardar(checada: ChecadaPendienteEntity) { dao.guardar(checada); hay.value = NetworkStatus.Available; delay(1_000) }
        }
        val cola = cola(seTarda).also { it.start() }
        runCurrent()
        assertThat(cola.checar(entrada())).isEqualTo(Checada.Registrada)
        assertThat(llegaron).hasSize(1)

        hay.value = NetworkStatus.Unavailable
        runCurrent()
        contesta = { no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        assertThat(cola.checar(entrada("beto"))).isInstanceOf(Checada.ConAviso::class.java)
    }

    /** Codex r4 #5: quien la mandaba no la pudo anotar. Sigue en la terminal y sube otra vez con su llave; la persona no espera esa segunda vuelta. */
    @Test fun `P1 si la respuesta no se pudo escribir, la persona no espera mas de sus 12 s`() = prueba {
        val roto = object : ChecadasPendientesDao by dao {
            override suspend fun borrar(llave: String) = if (llave == "k2") throw IOException("disk I/O error") else dao.borrar(llave)
        }
        val cola = cola(roto).also { it.start() }
        contesta = { delay(5_000); si(it) }
        val primera = async { cola.checar(entrada()) }
        delay(1_000)
        val segunda = async { cola.checar(salida().copy(llaveEntrada = "k1")) } // sube detrás de la primera, en el mismo turno
        delay(6_000)
        contesta = { if (llegaron.count { c -> c.llave == "k2" } > 1) delay(60_000) else delay(1_000); si(it) }
        assertThat(primera.await()).isEqualTo(Checada.Registrada)
        assertThat(segunda.await()).isEqualTo(Checada.Guardada(sinRed = false))
        assertThat(currentTime).isAtMost(1_000 + PLAZO_ENFRENTE_MS)
        assertThat(dao.pendientesDe("ana").map { it.llave }).containsExactly("k2")
    }

    /** Dirección r1: salió en la tablet sin internet y su segundo turno fue aquí. Al aceptarse ese turno, el de la tablet quedó atrás. */
    @Test fun `P1 el turno que choco y luego entro reemplaza al que recordaba la terminal`() = prueba {
        val cola = cola().also { it.start() }
        cola.asistencia("v1", "ana") { con(turno("tablet", 8)) }
        hay.value = NetworkStatus.Unavailable
        cola.checar(entrada())
        cola.checar(salida().copy(llaveEntrada = "k1"))
        contesta = { no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        hay.value = NetworkStatus.Available
        runCurrent()
        contesta = { si(it) } // la tablet por fin mandó su salida
        advanceTimeBy(3 * 60_000)
        assertThat(llegaron.takeLast(2).map { it.llave }).containsExactly("k1", "k2").inOrder()
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Recorrido del 30-dic en la PAX: la entrada que chocó siguió esperando su reintento (hasta 15 min) con el turno de antes ya cerrado, y no podía vender. */
    @Test fun `P1 en cuanto la lista dice que su turno de antes ya acabo, la entrada que chocaba sube sin esperar su reintento`() = prueba {
        val cola = conLaEntradaChocada()
        hay.value = NetworkStatus.Available
        advanceTimeBy(10 * 60_000) // ya chocó varias veces: el siguiente intento está a minutos
        cola.asistencia("v1", "ana") { con(turno("de-la-mañana", 8)) }
        runCurrent()
        val antes = llegaron.size
        cola.asistencia("v1", "ana") { con(turno("de-la-mañana", 8)) }
        runCurrent()
        assertThat(llegaron).hasSize(antes) // mientras siga abierto no insiste

        contesta = { si(it) } // la tablet por fin mandó su salida
        cola.asistencia("v1", "ana") { SIN_TURNO }
        runCurrent()
        assertThat(llegaron).hasSize(antes + 1)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("turno-k1")
    }

    /** Codex r11 #1: el rechazo que ya venía en camino volvía a poner la espera que la lectura acababa de soltar. */
    @Test fun `P1 aunque el rechazo anterior llegue despues de esa lectura, sale otra vez enseguida`() = prueba {
        val cola = conLaEntradaChocada()
        val vieneTarde = CompletableDeferred<Unit>()
        contesta = { vieneTarde.await(); no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        hay.value = NetworkStatus.Available
        runCurrent()
        contesta = { si(it) } // la tablet mandó su salida mientras tanto
        cola.asistencia("v1", "ana") { SIN_TURNO }
        runCurrent()
        val antes = llegaron.size
        vieneTarde.complete(Unit)
        runCurrent()
        assertThat(llegaron).hasSize(antes + 1)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("turno-k1")
    }

    @Test fun `si aun asi vuelve a chocar, espera su reintento, no insiste en cada lectura`() = prueba {
        val cola = conLaEntradaChocada()
        hay.value = NetworkStatus.Available
        runCurrent()
        cola.asistencia("v1", "ana") { SIN_TURNO } // sigue chocando: tiene un turno abierto en otra sucursal
        runCurrent()
        val antes = llegaron.size
        repeat(3) { cola.asistencia("v1", "ana") { SIN_TURNO }; runCurrent() }
        assertThat(llegaron).hasSize(antes)
    }

    /** Codex r2 #5 */
    @Test fun `P1 si el SERVIDOR dice que ese turno ya tiene salida, la terminal deja de darlo por abierto`() = prueba {
        val cola = cola()
        cola.asistencia("v1", "ana") { con(turno("t0", 8)) }
        contesta = { no(409, """{"code":"YA_TIENE_SALIDA","message":"Esta entrada ya tiene salida."}""") }
        cola.checar(salida().copy(timeEntryId = "t0"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.run { listOf(turno, aviso != null) }).isEqualTo(listOf(null, true))
    }

    /** Codex r3 #5: la pregunta «¿Registrar tu salida?» se abrió antes de que subiera su entrada y sólo conoce su llave. El SERVIDOR sí dice cuál. */
    @Test fun `P1 tambien deja de darlo por abierto si esa salida solo conocia la llave de su entrada`() = prueba {
        val cola = cola()
        cola.asistencia("v1", "ana") { con(turno("t0", 8)) }
        contesta = { no(409, """{"code":"YA_TIENE_SALIDA","message":"Esta entrada ya tiene salida.","details":{"timeEntryId":"t0"}}""") }
        cola.checar(salida().copy(llaveEntrada = "k0"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
        // Uno que empezó después no se toca: el SERVIDOR habló de otro.
        cola.asistencia("v1", "ana") { con(turno("t1", 9)) }
        cola.checar(salida().copy(llaveEntrada = "k0"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("t1")
    }

    // ───────────── Fotos y ubicación ─────────────

    @Test fun `P1 las fotos suben antes que la checada, se borran al quedar y un reintento no las repite`() = prueba {
        coEvery { subidor.uploadToPath(any(), any()) } answers { Result.success("https://fotos/${secondArg<String>()}") }
        contesta = { throw IOException("sin respuesta") }
        val cola = cola().also { it.start() }
        assertThat(cola.checar(entrada().copy(fotoPersona = foto(), fotoLugar = foto(), venueSlug = "tienda"))).isEqualTo(Checada.Guardada(sinRed = false))
        contesta = { si(it) }
        advanceTimeBy(121_000)
        assertThat(llegaron.last().checkInPhotoUrl).isEqualTo("https://fotos/venues/tienda/clockin/2026-12-28/ana_k1.jpg")
        assertThat(llegaron.last().facadePhotoUrl).isEqualTo("https://fotos/venues/tienda/facade/2026-12-28/ana_k1.jpg")
        assertThat(llegaron.last().checkOutPhotoUrl).isNull()
        coVerify(exactly = 2) { subidor.uploadToPath(any(), any()) }
        assertThat(File(context.filesDir, "checadas").listFiles().orEmpty()).isEmpty()
    }

    @Test fun `la salida manda su selfie y su comprobante en su lugar`() = prueba {
        coEvery { subidor.uploadToPath(any(), any()) } answers { Result.success(secondArg()) }
        cola().checar(salida().copy(timeEntryId = "t0", fotoPersona = foto(), fotoLugar = foto(), motivoSinFoto = "No hubo ventas"))
        llegaron.single().run {
            assertThat(checkOutPhotoUrl).contains("/clockin/")
            assertThat(depositPhotoUrl).contains("/deposit/")
            assertThat(listOf(checkInPhotoUrl, facadePhotoUrl)).containsExactly(null, null)
            assertThat(skipReason).isEqualTo("No hubo ventas")
        }
    }

    @Test fun `una foto ilegible no detiene la checada`() = prueba {
        coEvery { subidor.uploadToPath(any(), any()) } returns Result.failure(UnreadablePhotoException("dañada"))
        assertThat(cola().checar(entrada().copy(fotoPersona = foto()))).isInstanceOf(Checada.Registrada::class.java)
        assertThat(llegaron.single().checkInPhotoUrl).isNull()
    }

    @Test fun `una foto que no sube en un dia ya no detiene la checada`() = prueba {
        coEvery { subidor.uploadToPath(any(), any()) } returns Result.failure(IOException("Firebase"))
        cola().also { it.start() }.checar(entrada().copy(fotoPersona = foto()))
        advanceTimeBy(PLAZO_DE_LAS_FOTOS_MS - 60_000)
        assertThat(llegaron).isEmpty()
        advanceTimeBy(20 * 60_000)
        assertThat(llegaron.single().checkInPhotoUrl).isNull()
    }

    @Test fun `la ubicacion se busca con la checada ya guardada y viaja con ella`() = prueba {
        val r = cola().checar(entrada()) {
            assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(1)
            delay(5_000)
            LocationResult(19.4, -99.1, 12f)
        }
        assertThat(r).isInstanceOf(Checada.Registrada::class.java)
        assertThat(llegaron.single().run { listOf(latitude, longitude, accuracy) }).isEqualTo(listOf(19.4, -99.1, 12f))
    }

    @Test fun `sin internet no espera a la ubicacion, y si nunca llega sale sin ella`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        assertThat(cola.checar(entrada()) { awaitCancellation() }).isEqualTo(Checada.Guardada(sinRed = true))
        assertThat(currentTime).isEqualTo(0)
        hay.value = NetworkStatus.Available
        advanceTimeBy(44_000)
        assertThat(llegaron).isEmpty() // todavía la busca
        advanceTimeBy(2_000)
        assertThat(llegaron.single().latitude).isNull()
    }

    @Test fun `al arrancar borra las fotos que se quedaron sin checada`() = prueba {
        val carpeta = File(context.filesDir, "checadas").apply { mkdirs() }
        val vieja = File(carpeta, "x_persona.jpg").apply { writeText("x"); setLastModified(alas9 - 2 * 3_600_000) }
        val reciente = File(carpeta, "y_persona.jpg").apply { writeText("y"); setLastModified(alas9) }
        cola().start()
        runCurrent()
        assertThat(vieja.exists()).isFalse()
        assertThat(reciente.exists()).isTrue()
    }

    // ───────────── Un solo lugar sabe qué turno hay ─────────────

    @Test fun `con respuesta del SERVIDOR la recuerda, y sin ella dice que es lo ultimo que supo`() = prueba {
        val cola = cola()
        assertThat(cola.asistencia("v1", "ana") { con(turno("t0", 8)) }).isEqualTo(Asistencia(turno("t0", 8)))
        val a = cola.asistencia("v1", "ana") { SIN_RED }
        assertThat(a.turno?.id).isEqualTo("t0")
        assertThat(a.sinConexion).isTrue()
        // Un 4xx sí es una respuesta: no se tapa con lo guardado.
        val no = cola.asistencia("v1", "ana") { Result.failure(ApiException.HttpError(403, "no")) }
        assertThat(listOf(no.turno, no.sinConexion)).containsExactly(null, false)
        assertThat(no.error).isNotNull()
    }

    @Test fun `P1 una lectura que salio antes de la salida no la deshace`() = prueba {
        val cola = cola()
        cola.checar(entrada())
        var vez = 0
        val lectura = async {
            cola.asistencia("v1", "ana") {
                if (++vez > 1) return@asistencia SIN_TURNO
                delay(5_000) // salió antes de la salida y llega después
                con(turno("turno-k1", 9))
            }
        }
        runCurrent()
        cola.checar(salida().copy(timeEntryId = "turno-k1"))
        assertThat(lectura.await().turno).isNull()
        assertThat(vez).isEqualTo(2)
        assertThat(db.cachedTimeEntryDao().leer("v1", "ana")).isNull()
    }

    @Test fun `P1 Inicio y el vigia preguntan a la vez — la que salio antes y llega despues no tapa a la otra`() = prueba {
        val cola = cola()
        val vieja = async { cola.asistencia("v1", "ana") { delay(5_000); SIN_TURNO } }
        runCurrent()
        assertThat(cola.asistencia("v1", "ana") { con(turno("t9", 8)) }.turno?.id).isEqualTo("t9") // entró en otro aparato
        assertThat(vieja.await().turno?.id).isEqualTo("t9")
        assertThat(db.cachedTimeEntryDao().leer("v1", "ana")?.entryId).isEqualTo("t9")
    }

    /** Codex r9 #6: la primera la trajo y la quitó de la fila; la segunda se contestó antes de que subiera. */
    @Test fun `P1 una lista vacia que se cruzo no borra la entrada que la otra ya trajo`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola()
        cola.checar(entrada())
        val laTiene = con(turno("turno-k1", 9).copy(llaveEntrada = "k1"))
        val primera = async { cola.asistencia("v1", "ana") { delay(2_000); laTiene } }
        runCurrent()
        var vez = 0
        val segunda = async { cola.asistencia("v1", "ana") { if (++vez > 1) laTiene else { delay(5_000); SIN_TURNO } } }
        assertThat(primera.await().turno?.id).isEqualTo("turno-k1")
        assertThat(segunda.await().turno?.id).isEqualTo("turno-k1")
    }

    @Test fun `P1 una entrada repetida no pisa lo que la terminal ya sabe`() = prueba {
        val cola = cola()
        cola.asistencia("v1", "ana") { con(turno("otro", 10)) } // salió y volvió a entrar en otro aparato
        contesta = { si(it, """, "repetida": true""") }
        cola.checar(entrada())
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("otro")
    }

    /** Codex r1 #3 */
    @Test fun `P1 confirmada hasta la segunda vez, y otra vez sin red, la terminal sigue sabiendo que trabaja`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        contesta = { si(it, """, "repetida": true""") }
        advanceTimeBy(2 * 60_000)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("turno-k1")
    }

    /** Codex r2 #3: entre el toque y la segunda vez que subió, ese turno se cerró en la tablet. */
    @Test fun `P1 una entrada repetida cuyo turno ya termino no deja a la persona trabajando`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        contesta = { si(it, """, "repetida": true, "yaTerminada": true""") }
        advanceTimeBy(2 * 60_000)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Codex r3 #4: aceptar esa entrada ya había dejado atrás la que la terminal recordaba. */
    @Test fun `P1 una entrada repetida ya terminada tampoco revive el turno anterior, y respeta uno posterior`() = prueba {
        val cola = cola().also { it.start() }
        cola.asistencia("v1", "ana") { con(turno("tablet", 8)) }
        contesta = { throw IOException("se perdió la respuesta") }
        cola.checar(entrada())
        contesta = { si(it, """, "repetida": true, "yaTerminada": true""") }
        advanceTimeBy(3 * 60_000)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()

        cola.asistencia("v1", "ana") { con(turno("tablet2", 10)) }
        cola.checar(entrada()) // a las 9:03, y contestan que ya terminó
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("tablet2")
    }

    /** Codex r4 #6: se apuntaba esa entrada y luego su salida, y si fallaba la lectura de en medio quedaba trabajando. */
    @Test fun `P1 una entrada repetida ya terminada nunca se apunta como abierta`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val apuntadas = mutableListOf<String>()
        val recuerdo = object : CachedTimeEntryDao by db.cachedTimeEntryDao() {
            override suspend fun guardar(e: CachedTimeEntryEntity) { apuntadas += e.entryId; db.cachedTimeEntryDao().guardar(e) }
        }
        val cola = cola(recuerdo = recuerdo).also { it.start() }
        cola.checar(entrada())
        contesta = { si(it, """, "repetida": true, "yaTerminada": true""") }
        advanceTimeBy(2 * 60_000)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(apuntadas).isEmpty()
    }

    /** Codex r4 #7: el reloj de la terminal iba una hora adelantado; la hora buena es la que contesta el SERVIDOR. */
    @Test fun `P1 el turno posterior se respeta aunque el reloj de la terminal este adelantado`() = prueba {
        corrido = 3_600_000L // entra a las 9:00 y la terminal marca las 10:00
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        cola.asistencia("v1", "ana") { con(turno("tablet", 9).copy(clockInTime = LocalDateTime.of(2026, 12, 28, 9, 30))) }
        contesta = { si(it, """, "repetida": true, "yaTerminada": true, "hora": "2026-12-28T15:00:00.000Z"""") }
        advanceTimeBy(2 * 60_000)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("tablet")
    }

    @Test fun `P1 el turno que se recuerda empieza a la hora que dice el SERVIDOR`() = prueba {
        corrido = 3_600_000L
        contesta = { si(it, """, "hora": "2026-12-28T15:00:00.000Z"""") }
        val cola = cola()
        cola.checar(entrada())
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.clockInTime).isEqualTo(LocalDateTime.of(2026, 12, 28, 9, 0))
    }

    /** Codex r5 #1: Inicio lee el descanso que empezó en la tablet antes de que llegue la respuesta de su entrada. */
    @Test fun `P1 la confirmacion tardia de una entrada no termina el descanso que la terminal ya conoce`() = prueba {
        contesta = { delay(5_000); si(it, """, "hora": "2026-12-28T15:00:00.000Z"""") }
        val cola = cola()
        val checada = async { cola.checar(entrada()) }
        advanceTimeBy(1_000)
        assertThat(cola.asistencia("v1", "ana") { con(descansando) }.turno?.status).isEqualTo(TimeEntryStatus.ON_BREAK)
        assertThat(checada.await()).isEqualTo(Checada.Registrada)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.status).isEqualTo(TimeEntryStatus.ON_BREAK)
    }

    /** Codex r6 #1 y r8 #2: se perdió la respuesta de su entrada y salió a descanso en la tablet; con la terminal adelantada y hasta la madrugada. */
    @Test fun `P1 el descanso se ve aunque la entrada siga por subir, y ya no se vuelve a mandar`() = prueba {
        corrido = 7 * 3_600_000L // son las 3:00 p. m. y la terminal marca las 4:00
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola()
        cola.checar(entrada())
        advanceTimeBy(15_000)
        val enDescanso = descansando.copy(clockInTime = LocalDateTime.of(2026, 12, 28, 15, 0))
        corrido = 19 * 3_600_000L + 600_000L // 3:10 a. m.; la terminal marca las 4:10, otro día
        assertThat(cola.asistencia("v1", "ana") { con(enDescanso) }.run { listOf(turno?.status, porEnviar) }).isEqualTo(listOf(TimeEntryStatus.ON_BREAK, false))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    /** Codex r2 #3: además salió en la tablet, así que el SERVIDOR ya no enseña ninguno abierto. */
    @Test fun `P1 una entrada que el SERVIDOR ya tiene, y ya terminada, no deja a la persona trabajando`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola()
        cola.checar(entrada())
        advanceTimeBy(15_000)
        val terminado = turno("turno-k1", 9).copy(status = TimeEntryStatus.CLOCKED_OUT, llaveEntrada = "k1")
        assertThat(cola.asistencia("v1", "ana") { con(terminado) }.run { listOf(turno, porEnviar) }).isEqualTo(listOf(null, false))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Codex r9 #1: el reintento la encontró abierta, pero su respuesta llegó después de que la lista ya la enseñó terminada en la tablet. */
    @Test fun `P1 la respuesta atrasada de una entrada no revive su turno`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        val llega = CompletableDeferred<Unit>()
        contesta = { llega.await(); si(it, """, "repetida": true, "hora": "2026-12-28T15:00:00.000Z"""") }
        advanceTimeBy(5 * 60_000)
        assertThat(llegaron).hasSize(2)
        cola.asistencia("v1", "ana") { con(turno("turno-k1", 9).copy(status = TimeEntryStatus.CLOCKED_OUT, llaveEntrada = "k1")) }
        llega.complete(Unit)
        runCurrent()
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Codex r10 #1: aquí la lista es la vieja. La enseñó abierta, salió en la tablet, y la respuesta del reintento ya dice que acabó. */
    @Test fun `P1 si la respuesta dice que ese turno ya acabo, no sigue TRABAJANDO aunque la lista lo haya traido abierto`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        val llega = CompletableDeferred<Unit>()
        contesta = { llega.await(); si(it, """, "repetida": true, "yaTerminada": true, "hora": "2026-12-28T15:00:00.000Z"""") }
        advanceTimeBy(5 * 60_000)
        cola.asistencia("v1", "ana") { con(turno("turno-k1", 9).copy(llaveEntrada = "k1")) }
        llega.complete(Unit)
        runCurrent()
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /**
     * Codex r10 #2: salió en la tablet, que no tenía internet, y volvió a entrar aquí. El SERVIDOR no aceptaba esa entrada, así que la pantalla enseñaba
     * el turno de la mañana. La salida lleva los dos datos desde que se toca y el SERVIDOR elige (dirección r4).
     */
    @Test fun `P1 la salida lleva el turno que enseñaba la pantalla y la entrada que toco aqui justo antes`() = prueba {
        val cola = conLaEntradaChocada()
        cola.checar(salida().queCierra("de-la-mañana"))
        contesta = { comoElServidor(it) } // la tablet por fin mandó su salida
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(losDatos().takeLast(2)).isEqualTo(listOf(listOf(ENTRADA, null, null, null), listOf(SALIDA, "de-la-mañana", null, "k1")))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Codex r11 #3 y r13 #1: la entrada que choca no la detiene, así que la salida llega antes que ella. Y un 503 de la entrada no borra su choque. */
    @Test fun `P1 una salida que se adelanto a su entrada se reintenta igual, no se da por rechazada`() = prueba {
        val cola = conLaEntradaChocada()
        contesta = { if (it.tipo == ENTRADA) no(503, "") else comoElServidor(it) }
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(cola.checar(salida().queCierra("de-la-mañana"))).isEqualTo(Checada.Guardada(sinRed = false))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.run { listOf(turno, porEnviar, aviso) }).isEqualTo(listOf(null, true, null))
        contesta = { comoElServidor(it) }
        advanceTimeBy(20 * 60_000)
        assertThat(losDatos().filter { it[0] == SALIDA }.toSet()).containsExactly(listOf(SALIDA, "de-la-mañana", null, "k1"))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    /** Codex r12 #1: el SERVIDOR aceptó la entrada y se perdió la respuesta; su salida iba en camino. */
    @Test fun `P1 si la lista trae su entrada mientras su salida viaja, la salida sale otra vez igual y la cierra`() = prueba {
        val cola = conLaEntradaChocada()
        val llega = CompletableDeferred<Unit>()
        contesta = {
            if (it.tipo == ENTRADA) throw IOException("se perdió la respuesta")
            llega.await()
            noEsta()
        }
        hay.value = NetworkStatus.Available
        runCurrent()
        val marcada = async { cola.checar(salida().queCierra("de-la-mañana")) }
        runCurrent()
        cola.asistencia("v1", "ana") { con(turno("turno-k1", 9).copy(llaveEntrada = "k1")) }
        aceptadas += "k1"
        contesta = { comoElServidor(it) }
        llega.complete(Unit)
        advanceTimeBy(2 * 60_000)
        assertThat(marcada.await()).isEqualTo(Checada.Registrada)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Codex r12 #2: subía sin decir de qué turno era, y el SERVIDOR cerraba el que estuviera abierto a esa hora. */
    @Test fun `P1 si su entrada al final no se acepta, la salida se queda con el turno que nombraba`() = prueba {
        val cola = conLaEntradaChocada()
        contesta = {
            when {
                it.tipo == ENTRADA -> no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""")
                it.entradaDeAntes != null -> noEsta()
                else -> yaTieneSalida()
            }
        }
        hay.value = NetworkStatus.Available
        runCurrent()
        cola.checar(salida().queCierra("de-la-mañana"))
        advanceTimeBy(72 * 3_600_000L)
        assertThat(losDatos().last { it[0] == SALIDA }).isEqualTo(listOf(SALIDA, "de-la-mañana", null, null))
        assertThat(dao.contar("v1", porRevisar = true)).isEqualTo(2)
    }

    @Test fun `P1 tras una salida confirmada, la siguiente no nombra la entrada de antes, ni con la app reiniciada`() = prueba {
        val cola = conLaEntradaChocada()
        contesta = { if (it.tipo == ENTRADA) no(503, "") else si(it) } // pudo haber entrado: sigue por subir
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(cola.checar(salida().queCierra("de-la-mañana"))).isEqualTo(Checada.Registrada)
        assertThat(dao.pendientesDe("ana").map { it.tipo }).isEqualTo(listOf(ENTRADA))
        for (laCola in listOf(cola, cola())) { // entró en la tablet
            laCola.checar(salida().queCierra("de-la-tarde"))
            assertThat(losDatos().last { it[0] == SALIDA }).isEqualTo(listOf(SALIDA, "de-la-tarde", null, null))
        }
    }

    /** Codex r13 #4: la salida choca antes que su entrada, y a ésta le contestan 503 por días. */
    @Test fun `P1 a la salida no se le acaba el plazo mientras su entrada siga por subir`() = prueba {
        val cola = conLaEntradaChocada()
        contesta = { if (it.tipo == ENTRADA) no(503, "") else noEsta() }
        hay.value = NetworkStatus.Available
        runCurrent()
        cola.checar(salida().queCierra("de-la-mañana"))
        advanceTimeBy(PLAZO_DE_UN_CHOQUE_MS + 3 * 3_600_000)
        assertThat(dao.contar("v1", porRevisar = true)).isEqualTo(0)
        contesta = { comoElServidor(it) }
        advanceTimeBy(20 * 60_000)
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    /** Codex r13 #3: con «¿Registrar tu salida?» abierta sobre el turno de la mañana, el SERVIDOR aceptó la entrada que chocaba. */
    @Test fun `P1 la salida nombra su entrada aunque esa ya haya subido con la pregunta abierta`() = prueba {
        val cola = conLaEntradaChocada()
        contesta = { comoElServidor(it) }
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.checar(salida().queCierra("de-la-mañana"))).isEqualTo(Checada.Registrada)
        assertThat(losDatos().last()).isEqualTo(listOf(SALIDA, "de-la-mañana", null, "k1"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Lo mismo, con la terminal reiniciada entre la entrada y la salida: la que tocó antes la dice el disco. */
    @Test fun `P1 tambien la nombra si la terminal se reinicio entre las dos`() = prueba {
        conLaEntradaChocada()
        val cola = cola().also { it.start() }
        cola.checar(salida().queCierra("de-la-mañana"))
        assertThat(dao.pendientesDe("ana").last().run { listOf(timeEntryId, llaveEntrada, entradaId) }).isEqualTo(listOf("de-la-mañana", "k1", null))
    }

    /** Codex r14 #3: las dos cosas juntas. Se reinició con la entrada chocada, y el SERVIDOR la aceptó con la pregunta ya abierta. */
    @Test fun `P1 tambien la nombra si se reinicio y esa entrada subio con la pregunta abierta`() = prueba {
        conLaEntradaChocada().alcance.coroutineContext[kotlinx.coroutines.Job]!!.cancel() // esa app ya murió
        val cola = cola().also { it.start() }
        contesta = { comoElServidor(it) }
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        assertThat(cola.checar(salida().queCierra("de-la-mañana"))).isEqualTo(Checada.Registrada)
        assertThat(losDatos().last()).isEqualTo(listOf(SALIDA, "de-la-mañana", null, "k1"))
    }

    /** Codex r14 #1: salió y volvió a entrar en la tablet. La terminal sólo supo lo primero, y sin internet toca «¿No es así?» → «Marcar salida». */
    @Test fun `P1 una salida sin turno en la pantalla no nombra una entrada que ya termino`() = prueba {
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.turno).isNull()
        cola.checar(salida())
        assertThat(losDatos().last()).isEqualTo(listOf(SALIDA, null, null, null))
    }

    /** Y si esa entrada sigue por subir, sí: el SERVIDOR todavía no la conoce. */
    @Test fun `P1 una salida sin turno en la pantalla si nombra la entrada que sigue por subir`() = prueba {
        val cola = conLaEntradaChocada()
        cola.asistencia("v1", "ana") { SIN_TURNO }
        cola.checar(salida())
        assertThat(dao.pendientesDe("ana").last().run { listOf(timeEntryId, llaveEntrada) }).isEqualTo(listOf(null, "k1"))
    }

    /** Codex r14 #4: el «no encontramos esa entrada» de la salida venía de antes de que el SERVIDOR la aceptara, y la persona ya tocó otra entrada. */
    @Test fun `P1 la entrada que sigue no se adelanta a una salida cuya entrada acaba de subir`() = prueba {
        val cola = conLaEntradaChocada()
        val llega = CompletableDeferred<Unit>()
        contesta = {
            if (it.tipo == ENTRADA) throw IOException("se perdió la respuesta")
            llega.await()
            noEsta()
        }
        hay.value = NetworkStatus.Available
        runCurrent()
        val salio = async { cola.checar(salida().queCierra("de-la-mañana")) }
        runCurrent()
        cola.asistencia("v1", "ana") { con(turno("turno-k1", 9).copy(llaveEntrada = "k1")) }
        aceptadas += "k1"
        val volvio = async { cola.checar(entrada()) }
        runCurrent()
        contesta = { comoElServidor(it) }
        llega.complete(Unit)
        runCurrent()
        assertThat(losDatos().takeLast(3).map { it[0] }).isEqualTo(listOf(SALIDA, SALIDA, ENTRADA))
        assertThat(salio.await()).isNotInstanceOf(Checada.ConAviso::class.java)
        assertThat(volvio.await()).isEqualTo(Checada.Registrada)
    }

    /** Codex r12 #3, r14 #2 y r15 #1: tocó «Entrada» otra vez y se la rechazaron enfrente. Aunque lea el aviso y la app se reinicie, da lo mismo. */
    @Test fun `P1 una entrada rechazada es como si no la hubiera tocado, la salida nombra la de antes`() = prueba {
        val cola = conLaEntradaChocada()
        contesta = { if (it.tipo == ENTRADA) no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") else noEsta() }
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(cola.checar(entrada())).isInstanceOf(Checada.ConAviso::class.java)
        suspend fun queNombra(cola: ColaDeChecadas): String? {
            val fila = salida().queCierra("de-la-mañana")
            cola.checar(fila)
            return dao.porLlave(fila.llave)!!.llaveEntrada.also { dao.borrar(fila.llave) }
        }
        assertThat(listOf(queNombra(cola), queNombra(cola()))).isEqualTo(listOf("k1", "k1"))
        cola.quitar("k2")
        runCurrent()
        assertThat(dao.porLlave("k2")).isNull()
        assertThat(listOf(queNombra(cola), queNombra(cola()))).isEqualTo(listOf("k1", "k1"))
    }

    /** El turno de la mañana sigue abierto en la tablet: choca toda entrada, y la salida que no nombra una que falte lo cierra. */
    private fun conElTurnoAbierto(yaExisten: Set<String> = emptySet()): suspend (ChecadaDto) -> Response<ResponseBody> {
        var cerrado = false
        val repetidas = mutableSetOf<String>()
        return { c ->
            when {
                c.tipo == ENTRADA && c.llave in repetidas -> no(409, """{"code":"ENTRADA_REPETIDA","message":"Ya tenías una entrada abierta."}""")
                c.tipo == ENTRADA && cerrado -> si(c, if (c.llave in yaExisten) """, "repetida": true, "yaTerminada": true""" else "")
                c.tipo == ENTRADA -> no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""")
                cerrado || c.llaveEntrada != null -> noEsta()
                else -> si(c.copy(timeEntryId = "de-la-mañana")).also { cerrado = true; repetidas += c.entradasSinConfirmar.orEmpty() - yaExisten }
            }
        }
    }

    /** Reintentarla después de la salida abría otro turno (Codex r16 #1): sale en ese momento y el SERVIDOR dice que era repetida. */
    @Test fun `P1 tras su salida, la entrada que chocaba ya no abre otro turno, y se le dice`() = prueba {
        val cola = conLaEntradaChocada()
        cola.checar(salida().queCierra("de-la-mañana"))
        contesta = conElTurnoAbierto()
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(llegaron.takeLast(2).map { it.tipo }).isEqualTo(listOf(SALIDA, ENTRADA))
        val queda = cola.asistencia("v1", "ana") { SIN_TURNO }
        assertThat(listOf(queda.turno, queda.porEnviar)).isEqualTo(listOf(null, false))
        assertThat(queda.aviso!!.texto.plano()).isEqualTo("Tu entrada de las 9:00 a. m. no se registró. Ya tenías una entrada abierta.")
        val mandadas = llegaron.size
        advanceTimeBy(60 * 60_000)
        assertThat(llegaron).hasSize(mandadas)
    }

    @Test fun `P1 con dos entradas y dos salidas sin internet, la que cierra el turno nombra las dos y ninguna abre otro (Codex r17 #2)`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        listOf(entrada(), entrada(), salida(), salida()).forEach { cola.checar(it) }
        contesta = conElTurnoAbierto()
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(listOf("k1", "k2").map { dao.porLlave(it)?.codigo }).isEqualTo(listOf("ENTRADA_REPETIDA", "ENTRADA_REPETIDA"))
        assertThat(dao.pendientesDe("ana").map { it.llave }).isEqualTo(listOf("k3")) // su salida, que ya no tiene qué cerrar
    }

    @Test fun `P1 la que si entro, porque su primera peticion llego tarde, se confirma sola (Codex r17 #1)`() = prueba {
        val cola = conLaEntradaChocada()
        cola.checar(salida().queCierra("de-la-mañana"))
        contesta = conElTurnoAbierto(yaExisten = setOf("k1"))
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    /** Se la rechazaron enfrente: ya no sale sola, pero el SERVIDOR lo sabe por la primera salida que sube, y sólo por ésa. */
    @Test fun `P1 la que ya tiene su aviso tambien va en la primera salida que sube, y solo en esa`() = prueba {
        val cola = cola()
        contesta = { if (it.tipo == ENTRADA) no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") else si(it) }
        cola.checar(entrada())
        cola.checar(salida().queCierra("de-la-mañana"))
        cola.checar(salida().queCierra("el-tercero"))
        assertThat(llegaron.takeLast(2).map { it.entradasSinConfirmar }).isEqualTo(listOf(listOf("k1"), null))
    }

    /** Dirección r3: después de esa salida entró en la tablet, y aquí marcó también la salida de ese turno. */
    @Test fun `P1 de una entrada solo es la salida que le sigue, no la de un turno que abrio despues en otro aparato`() = prueba {
        val cola = conLaEntradaChocada()
        cola.checar(salida().queCierra("de-la-mañana"))
        cola.checar(salida().queCierra("el-tercero"))
        contesta = { comoElServidor(it) }
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(losDatos().takeLast(3).map { it.drop(1) })
            .isEqualTo(listOf(listOf(null, null, null), listOf("de-la-mañana", null, "k1"), listOf("el-tercero", null, null)))
    }

    /** La salida nombraba el turno de la mañana, y la lista trajo abierto el de su entrada: quien ya la marcó no vuelve a leer «Trabajando». */
    @Test fun `P1 el turno de su entrada, si lo trae la lista, tampoco sale abierto`() = prueba {
        val cola = conLaEntradaChocada()
        cola.checar(salida().queCierra("de-la-mañana"))
        assertThat(cola.asistencia("v1", "ana") { con(turno("turno-k1", 9).copy(llaveEntrada = "k1")) }.turno).isNull()
        assertThat(cola().asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Su entrada subió sin respuesta, salió y volvió a entrar en la tablet, y aquí marcó la salida de ese segundo turno: el que nombra empezó después. */
    @Test fun `P1 la salida de un turno que abrio despues en la tablet tambien lo nombra`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        corrido += 5 * 3_600_000L
        cola.checar(salida().queCierra(cola.asistencia("v1", "ana") { con(turno("el-segundo", 13)) }.turno!!.id))
        contesta = { if (it.tipo == ENTRADA) si(it, """, "repetida": true, "yaTerminada": true""") else si(it) }
        advanceTimeBy(5 * 60_000)
        assertThat(losDatos().last()).isEqualTo(listOf(SALIDA, "el-segundo", null, "k1"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    private fun losDatos() = llegaron.map { listOf(it.tipo, it.timeEntryId, it.llaveEntrada, it.entradaDeAntes) }

    private fun yaTieneSalida() = no(409, """{"code":"YA_TIENE_SALIDA","message":"Ya tiene salida.","details":{"timeEntryId":"de-la-mañana"}}""")
    private fun noEsta() = no(404, """{"code":"ENTRADA_NO_ENCONTRADA","message":"No encontramos esa entrada."}""")

    /** El SERVIDOR cuando el turno de la mañana ya terminó en la tablet: acepta la entrada, y la salida es de ella en cuanto la conoce. */
    private val aceptadas = mutableSetOf<String>()
    private fun comoElServidor(c: ChecadaDto): Response<ResponseBody> = when {
        c.tipo == ENTRADA -> si(c).also { aceptadas += c.llave }
        c.entradaDeAntes == null -> si(c)
        c.entradaDeAntes in aceptadas -> si(c.copy(timeEntryId = "turno-${c.entradaDeAntes}"))
        else -> noEsta()
    }

    /** Codex r9 #5 */
    @Test fun `si la lista ya trae la entrada mientras su persona espera, le dice que quedo registrada`() = prueba {
        contesta = { delay(5_000); throw IOException("se perdió la respuesta") }
        val cola = cola()
        val checada = async { cola.checar(entrada()) }
        advanceTimeBy(1_000)
        cola.asistencia("v1", "ana") { con(turno("turno-k1", 9).copy(llaveEntrada = "k1")) }
        assertThat(checada.await()).isEqualTo(Checada.Registrada)
    }

    /** Codex r8 #3: salió en la tablet, que sigue sin internet, y volvió a entrar aquí. El SERVIDOR todavía enseña el turno de la mañana. */
    @Test fun `P1 la salida es del turno que abrio aqui, no del que el SERVIDOR todavia no sabe que cerro`() = prueba {
        contesta = { throw IOException("no alcanzó a subir") }
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        corrido += 60_000
        val visto = cola.asistencia("v1", "ana") { con(turno("de-la-mañana", 8)) }.turno!!
        cola.checar(salida().queCierra(visto.id))
        contesta = { comoElServidor(it) }
        advanceTimeBy(5 * 60_000)
        assertThat(losDatos().takeLast(2)).isEqualTo(listOf(listOf(ENTRADA, null, null, null), listOf(SALIDA, null, "k1", null)))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
    }

    /** Codex r1 #6 y r8 #1: la terminal recordaba el turno de la mañana, y se apaga justo antes de cada cosa que escribe al confirmarse la entrada. */
    @Test fun `P1 si se apaga a media confirmacion, quien ya marco su salida no vuelve a TRABAJANDO`() = prueba {
        for (donde in listOf("ponerTurno", "borrar", "recordar")) {
            db.clearAllTables()
            hay.value = NetworkStatus.Available
            var apagada = false
            fun quizas(paso: String) { if (apagada && paso == donde) throw IllegalStateException("se apagó en $paso") }
            val fila = object : ChecadasPendientesDao by dao {
                override suspend fun ponerTurno(llaveEntrada: String, timeEntryId: String) { quizas("ponerTurno"); dao.ponerTurno(llaveEntrada, timeEntryId) }
                override suspend fun borrar(llave: String) { quizas("borrar"); dao.borrar(llave) }
            }
            val recuerdo = object : CachedTimeEntryDao by db.cachedTimeEntryDao() {
                override suspend fun guardar(e: CachedTimeEntryEntity) { quizas("recordar"); db.cachedTimeEntryDao().guardar(e) }
            }
            val cola = cola(fila, recuerdo).also { it.start() }
            cola.asistencia("v1", "ana") { con(turno("de-la-mañana", 8)) }
            hay.value = NetworkStatus.Unavailable
            val suya = entrada()
            cola.checar(suya)
            corrido += 60_000
            cola.checar(salida().copy(llaveEntrada = suya.llave))
            apagada = true
            hay.value = NetworkStatus.Available
            runCurrent()
            hay.value = NetworkStatus.Unavailable
            cola.alcance.cancel()
            assertWithMessage(donde).that(cola().asistencia("v1", "ana") { SIN_RED }.turno).isNull()
        }
    }

    /** Codex r5 #3: con «¿Registrar tu salida?» abierta subió su entrada (ya terminada) y la terminal supo del turno que abrió en la tablet. */
    @Test fun `P1 la salida de una entrada que subio con la pregunta abierta no tapa el turno de hoy`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val guardadas = mutableListOf<ChecadaPendienteEntity>()
        val conRegistro = object : ChecadasPendientesDao by dao {
            override suspend fun guardar(checada: ChecadaPendienteEntity) { guardadas += checada; dao.guardar(checada) }
        }
        val cola = cola(conRegistro).also { it.start() }
        cola.checar(entrada())
        contesta = { si(it, """, "repetida": true, "yaTerminada": true""") }
        hay.value = NetworkStatus.Available
        runCurrent()
        corrido = 3 * 3_600_000L
        cola.asistencia("v1", "ana") { con(turno("tablet", 11)) }
        hay.value = NetworkStatus.Unavailable
        cola.checar(salida().queCierra("local:k1"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("tablet")
        assertThat(guardadas.last().run { listOf(llaveEntrada, entradaId) }).isEqualTo(listOf("k1", "turno-k1")) // Codex r6 #2: de una sola vez, por si la app muere ahí
        hay.value = NetworkStatus.Available
        runCurrent()
        assertThat(losDatos().last()).isEqualTo(listOf(SALIDA, null, "k1", null))
    }

    @Test fun `P1 quien salio y volvio a entrar sin internet sigue trabajando aunque el SERVIDOR todavia enseñe el turno anterior`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola()
        cola.checar(salida().copy(timeEntryId = "t0"))
        cola.checar(entrada())
        advanceTimeBy(15_000)
        assertThat(cola.asistencia("v1", "ana") { con(turno("t0", 8)) }.turno?.id).isEqualTo("local:k2")
    }

    @Test fun `P1 la entrada de hoy manda aunque la de ayer se confirme despues`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        corrido = 24 * 3_600_000L // se fue sin marcar su salida y entra al día siguiente, todavía sin internet
        cola.checar(entrada())
        contesta = { if (it.llave == "k1") si(it) else throw IOException("se cayó otra vez") }
        hay.value = NetworkStatus.Available
        runCurrent()
        hay.value = NetworkStatus.Unavailable
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("local:k2")
    }

    /** Codex r7 #1: salió ayer en la tablet, que sigue sin internet. Al recibir la entrada de hoy, el SERVIDOR cierra el de ayer. */
    @Test fun `P1 el turno de ayer que el SERVIDOR todavia enseña no esconde la entrada de hoy`() = prueba {
        val ayer = turno("ayer", 14).run { copy(clockInTime = clockInTime.minusDays(1)) }
        contesta = { throw IOException("no alcanzó a subir") }
        val cola = cola()
        cola.checar(entrada())
        advanceTimeBy(15_000)
        assertThat(cola.asistencia("v1", "ana") { con(ayer) }.turno?.id).isEqualTo("local:k1") // la salida de hoy nombra la de hoy
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("local:k1")
    }

    /** Codex r7 #2: se perdió la respuesta de su entrada, salió del turno que ya enseñaba el SERVIDOR, y su gerente lo cerró. */
    @Test fun `P1 quien ya marco su salida no vuelve a TRABAJANDO porque su entrada siga por subir`() = prueba {
        contesta = { throw IOException("se perdió la respuesta") }
        val cola = cola()
        cola.checar(entrada())
        advanceTimeBy(15_000)
        val suyo = cola.asistencia("v1", "ana") { con(turno("turno-k1", 9).copy(llaveEntrada = "k1")) }.turno!!
        cola.checar(salida().queCierra(suyo.id))
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.turno).isNull()
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Codex r1 #5: lo que Inicio enseña mientras el SERVIDOR contesta. */
    @Test fun `P1 lo que sabe la terminal ya trae lo que se acaba de checar, sin preguntarle a nadie`() = prueba {
        val cola = cola()
        cola.asistencia("v1", "ana") { con(turno("t0", 8)) }
        assertThat(cola.loQueSabe("v1", "ana", false).turno?.id).isEqualTo("t0")
        hay.value = NetworkStatus.Unavailable
        cola.checar(salida().copy(timeEntryId = "t0"))
        assertThat(cola.loQueSabe("v1", "ana", false).run { listOf(turno, porEnviar) }).isEqualTo(listOf(null, true))
    }

    /** Codex r1 #7 */
    @Test fun `P1 la hora es la del negocio, no la del centro`() = prueba {
        every { guardado.getVenueTimezone() } returns "America/Cancun"
        hay.value = NetworkStatus.Unavailable
        val cola = cola()
        cola.checar(entrada())
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.clockInTime).isEqualTo(LocalDateTime.of(2026, 12, 28, 10, 0))
        // Lo que confirma el SERVIDOR se recuerda a esa misma hora, también después de reiniciar.
        cola.asistencia("v1", "beto") { con(turno("t9", 10)) }
        assertThat(cola().asistencia("v1", "beto") { SIN_RED }.turno?.clockInTime).isEqualTo(LocalDateTime.of(2026, 12, 28, 10, 0))
    }

    /** Codex r2 #7: la app de antes guardaba la hora del centro, sin decirlo. */
    @Test fun `P1 el turno que guardo la version anterior se lee a la hora del negocio`() = prueba {
        every { guardado.getVenueTimezone() } returns "America/Tijuana" // dos horas antes que el centro
        db.cachedTimeEntryDao().guardar(CachedTimeEntryEntity("v1", "ana", "t0", "CLOCKED_IN", "2026-12-28T09:00", 0))
        hay.value = NetworkStatus.Unavailable
        val cola = cola()
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.clockInTime).isEqualTo(LocalDateTime.of(2026, 12, 28, 7, 0))
        cola.checar(salida()) // a las 9:00 del centro, 7:00 aquí
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    /** Codex r2 #8: el 1 de noviembre la 1:30 a. m. pasa dos veces en la frontera. */
    @Test fun `una salida tapa a su entrada aunque el reloj se haya atrasado entre las dos`() = prueba {
        every { guardado.getVenueTimezone() } returns "America/Tijuana"
        hay.value = NetworkStatus.Unavailable
        corrido = Instant.parse("2026-11-01T08:50:00Z").toEpochMilli() - alas9 // 1:50 a. m., la primera
        val cola = cola()
        cola.checar(entrada())
        corrido += 40 * 60_000L // 1:30 a. m., la segunda
        cola.checar(salida().copy(llaveEntrada = "k1"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno).isNull()
    }

    @Test fun `P1 una salida solo quita el turno que cerro`() = prueba {
        val cola = cola()
        cola.asistencia("v1", "ana") { con(turno("nuevo", 8)) }
        cola.checar(salida().copy(timeEntryId = "viejo"))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.turno?.id).isEqualTo("nuevo")
    }

    @Test fun `P1 una salida por subir solo tapa el turno que nombra, y sin nombre el que ya habia empezado`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola()
        cola.checar(salida().copy(timeEntryId = "t0"))
        suspend fun ve(t: TimeEntry, quien: String) = cola.asistencia("v1", quien) { con(t) }.turno?.id
        assertThat(ve(turno("t0", 8), "ana")).isNull()
        assertThat(ve(turno("t9", 8), "ana")).isEqualTo("t9")
        cola.checar(entrada("beto").copy(tipo = SALIDA))
        assertThat(ve(turno("t0", 8), "beto")).isNull()
        assertThat(ve(turno("t9", 10), "beto")).isEqualTo("t9") // entró después en otro aparato
    }

    @Test fun `P1 una entrada por subir no tapa un turno que empezo despues`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola()
        cola.checar(entrada())
        assertThat(cola.asistencia("v1", "ana") { SIN_TURNO }.turno?.id).isEqualTo("local:k1")
        assertThat(cola.asistencia("v1", "ana") { con(turno("t9", 10)) }.turno?.id).isEqualTo("t9")
    }

    @Test fun `un turno de ayer sin internet ya no se da por abierto, pero con el SERVIDOR manda el`() = prueba {
        val cola = cola()
        val ayer = turno("t0", 9).copy(clockInTime = LocalDateTime.of(2026, 12, 27, 9, 0))
        assertThat(cola.asistencia("v1", "ana") { con(ayer) }.turno?.id).isEqualTo("t0")
        // Codex r4 #2: ya no cuenta como abierto, pero Inicio lo sigue enseñando, también donde la entrada es opcional.
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.run { listOf(turno, sinSalida?.id, tieneTurno) }).isEqualTo(listOf(null, "t0", true))
    }

    /** Codex r3 #3: entró a las 4 p. m. sin internet y sale a las 4:05 a. m.: la tarjeta sólo decía «Por enviar» y no había cómo marcar la salida. */
    @Test fun `P1 un turno que se da por acabado sin haber subido todavia deja marcar su salida`() = prueba {
        hay.value = NetworkStatus.Unavailable
        corrido = 7 * 3_600_000L
        val cola = cola()
        cola.checar(entrada())
        corrido += 12 * 3_600_000L + 5 * 60_000L
        val a = cola.asistencia("v1", "ana") { SIN_RED }
        assertThat(listOf(a.turno, a.sinConexion, a.porEnviar)).isEqualTo(listOf(null, true, false))
        // Codex r4 #1: sin decir de qué turno es, el SERVIDOR que ya lo cerró contesta «No tienes entrada registrada» y al gerente no le queda la nota.
        assertThat(a.sinSalida?.id).isEqualTo("local:k1")
        cola.checar(salida().queCierra(a.sinSalida!!.id))
        assertThat(cola.asistencia("v1", "ana") { SIN_RED }.run { listOf(turno, sinSalida, porEnviar) }).isEqualTo(listOf(null, null, true))
        hay.value = NetworkStatus.Available
        cola.start()
        runCurrent()
        assertThat(losDatos()).isEqualTo(listOf(listOf(ENTRADA, null, null, null), listOf(SALIDA, null, "k1", null)))
    }

    // ───────────── De quién es y hasta cuándo ─────────────

    @Test fun `el turno que recuerda la terminal se acaba a las 4 a m, y nunca antes de 12 h`() {
        val entro = LocalDateTime.of(2026, 12, 28, 9, 0)
        assertThat(turnoAcabado(entro, LocalDateTime.of(2026, 12, 29, 3, 59))).isFalse()
        assertThat(turnoAcabado(entro, LocalDateTime.of(2026, 12, 29, 4, 0))).isTrue()
        val deNoche = LocalDateTime.of(2026, 12, 28, 22, 0)
        assertThat(turnoAcabado(deNoche, LocalDateTime.of(2026, 12, 29, 9, 59))).isFalse()
        assertThat(turnoAcabado(deNoche, LocalDateTime.of(2026, 12, 29, 10, 0))).isTrue()
    }

    @Test fun `P1 lo de una persona o de otra sucursal no se le enseña a quien no es`() = prueba {
        hay.value = NetworkStatus.Unavailable
        val cola = cola()
        cola.checar(entrada())
        assertThat(cola.asistencia("v1", "beto") { SIN_RED }).isEqualTo(cola.asistencia("v2", "ana") { SIN_RED })
        assertThat(cola.asistencia("v1", "beto") { SIN_RED }.run { listOf(turno, aviso, porEnviar) }).containsExactly(null, null, false)
    }

    // ───────────── Aparato ─────────────

    private fun prueba(bloque: suspend TestScope.() -> Unit) = runTest {
        try { bloque() } finally { colas.forEach { it.alcance.coroutineContext[kotlinx.coroutines.Job]?.cancel() } }
    }

    private val colas = mutableListOf<ColaDeChecadas>()

    private fun TestScope.cola(dao: ChecadasPendientesDao = this@ColaDeChecadasTest.dao, recuerdo: CachedTimeEntryDao = db.cachedTimeEntryDao()) =
        ColaDeChecadas(dao, api, subidor, recuerdo, red, conexion, guardado, context).also {
            it.alcance = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            it.reloj = { alas9 + currentTime + corrido }
            it.monotono = { currentTime + if (arranque == 1) 50_000 else 0 }
            it.arranque = { arranque }
            colas += it
        }

    /** Sin internet marcó su entrada (`k1`), al subir chocó con el turno de la mañana, y se volvió a ir el internet. */
    private suspend fun TestScope.conLaEntradaChocada(): ColaDeChecadas {
        hay.value = NetworkStatus.Unavailable
        val cola = cola().also { it.start() }
        cola.checar(entrada())
        contesta = { no(409, """{"code":"YA_TIENE_ENTRADA","message":"Ya tienes una entrada abierta."}""") }
        hay.value = NetworkStatus.Available
        runCurrent()
        hay.value = NetworkStatus.Unavailable
        runCurrent()
        corrido += 60_000
        assertThat(cola.asistencia("v1", "ana") { con(turno("de-la-mañana", 8)) }.turno?.id).isEqualTo("de-la-mañana")
        return cola
    }

    private fun entrada(quien: String = "ana") =
        ChecadaPendienteEntity("k${++llaves}", "v1", null, quien, ENTRADA, firma = "firma-$quien")

    private fun salida() = entrada().copy(tipo = SALIDA)

    private fun foto(): String = File(context.cacheDir, "foto-${System.nanoTime()}.jpg").apply { writeText("jpg") }.absolutePath

    private fun turno(id: String, hora: Int) = TimeEntry(
        id = id, staffId = "ana", staffName = "Empleado", venueId = "v1", clockInTime = LocalDateTime.of(2026, 12, 28, hora, 0), clockOutTime = null,
        jobRole = null, totalHours = null, breakMinutes = 0, status = TimeEntryStatus.CLOCKED_IN, checkInPhotoUrl = null, breaks = emptyList(),
    )

    /** El turno que abrió la entrada `k1`, en descanso desde otro aparato. */
    private val descansando = turno("turno-k1", 9).copy(status = TimeEntryStatus.ON_BREAK, llaveEntrada = "k1")

    /** Según la máquina, «a. m.» trae espacios que no se cortan. */
    private fun String.plano() = replace(Regex("[\\u00A0\\u202F]"), " ")

    private fun yaCerrado(c: ChecadaDto) = si(c, """, "hora": "2026-12-28T14:30:00Z", "totalHours": 8, "salidaNoUsada": true""")

    private fun si(c: ChecadaDto, mas: String = ""): Response<ResponseBody> =
        Response.success("""{"timeEntryId":"${c.timeEntryId ?: "turno-${c.llaveEntrada ?: c.llave}"}"$mas}""".toResponseBody())

    private fun no(status: Int, cuerpo: String): Response<ResponseBody> = Response.error(status, cuerpo.toResponseBody())
}

private val SIN_RED = Result.failure<List<TimeEntry>>(ApiException.NetworkError(IOException("Unable to resolve host")))
private val SIN_TURNO = Result.success(emptyList<TimeEntry>())
private fun con(vararg turnos: TimeEntry) = Result.success(turnos.toList())
