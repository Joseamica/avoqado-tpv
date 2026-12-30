package com.jaac.avoqado_tpv.core.presentation.viewmodels

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.core.data.local.dao.ProductCategoryDao
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.presentation.screens.motivoDeAsistencia
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.features.authentication.domain.models.VenueStatus
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.timeclock.data.colaSinPendientes
import com.jaac.avoqado_tpv.features.timeclock.data.dto.TimeEntriesListResponseDto
import com.jaac.avoqado_tpv.features.timeclock.data.repository.TimeEntryRepositoryImpl
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.time.LocalDateTime

/**
 * «Cobrar sin red», D4: el reloj checador se recuerda sin red.
 *
 * Con `requireClockInToLogin` encendido, sin red no se podía leer la entrada activa, `HomeViewModel` se quedaba
 * sin turno y TODOS los botones (Cobrar incluido) quedaban apagados con «Registra tu entrada».
 * Ahora, si el servidor no contestó, se usa la última entrada que ESTE aparato confirmó para ESA persona en ESE negocio
 * (igual que el turno guardado); un 4xx sí es una respuesta y no se sustituye.
 *
 * Los tests del ViewModel usan `Dispatchers.IO` de verdad (el `fetchAttendanceState` lo lanza ahí): por eso `runBlocking`
 * con tope en tiempo real y no `runTest` (el tiempo virtual dispararía el tope antes de que termine el hilo de IO).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AsistenciaSinRedTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val creados = mutableListOf<HomeViewModel>()
    private val sinContestar = mutableListOf<kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>>()

    private lateinit var secureStorage: SecureStorage
    private val authRepository = mockk<com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository>(relaxed = true)
    private lateinit var timeEntryRepository: TimeEntryRepository
    private lateinit var tpvSettingsRepository: com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
    private lateinit var connectionStateManager: com.jaac.avoqado_tpv.core.util.ConnectionStateManager
    private lateinit var sessionManager: SessionManager
    private lateinit var socketManager: com.jaac.avoqado_tpv.core.data.realtime.SocketManager
    private lateinit var connectionEventManager: com.jaac.avoqado_tpv.core.util.ConnectionEventManager
    private lateinit var updateCheckManager: com.jaac.avoqado_tpv.core.util.UpdateCheckManager
    private lateinit var actionableSales: com.jaac.avoqado_tpv.features.verification.data.ActionableSalesRepository
    private val dao = DaoEnMemoria()

    /** 21-oct-2026, 11:00 en México: el turno de las 9:30 sigue vigente. */
    private val cola = colaSinPendientes(dao) { java.time.Instant.parse("2026-10-21T17:00:00Z").toEpochMilli() }

    /** Un DAO en memoria con la misma llave (negocio + persona) que el real: así «otra persona» se prueba de verdad. */
    private class DaoEnMemoria : CachedTimeEntryDao {
        val filas = mutableMapOf<Pair<String, String>, CachedTimeEntryEntity>()
        override suspend fun guardar(e: CachedTimeEntryEntity) { filas[e.venueId to e.staffId] = e }
        override suspend fun leer(venueId: String, staffId: String) = filas[venueId to staffId]
        override suspend fun borrar(venueId: String, staffId: String) { filas.remove(venueId to staffId) }
    }

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        secureStorage = mockk(relaxed = true)
        timeEntryRepository = mockk(relaxed = true)
        tpvSettingsRepository = mockk(relaxed = true)
        connectionStateManager = mockk(relaxed = true)
        sessionManager = mockk(relaxed = true)
        socketManager = mockk(relaxed = true)
        connectionEventManager = mockk(relaxed = true)
        updateCheckManager = mockk(relaxed = true)
        actionableSales = mockk(relaxed = true)
        every { actionableSales.observe(any()) } returns kotlinx.coroutines.flow.flowOf(
            com.jaac.avoqado_tpv.features.verification.data.ActionableState(emptyList(), isOffline = false, nextCursor = null),
        )

        every { connectionStateManager.connectionState } returns
            MutableStateFlow(com.jaac.avoqado_tpv.core.util.ConnectionState())
        every { sessionManager.sessionEvents } returns MutableSharedFlow()
        every { socketManager.events } returns MutableSharedFlow()
        every { socketManager.isConnected } returns MutableSharedFlow()
        every { connectionEventManager.connectionRestoredEvents } returns MutableSharedFlow()
        every { updateCheckManager.pendingUpdate } returns MutableStateFlow(null)

        every { secureStorage.getVenueStatus() } returns VenueStatus.ACTIVE
        every { secureStorage.getVenueId() } returns VENUE
        every { secureStorage.getStaffId() } returns STAFF
        every { secureStorage.getToken() } returns "jwt-token"
        every { tpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT.copy(requireClockInToLogin = true)
    }

    @After
    fun tearDown() {
        sinContestar.forEach { it.complete(sinRed()) } // si la prueba falló antes de contestar, la limpieza la esperaría para siempre
        try {
            runBlocking {
                creados.forEach { it.viewModelScope.cancel() }
                creados.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        } finally {
            creados.clear()
            soltarMain()
            unmockkAll()
        }
    }

    // ───────────────────────── HomeViewModel ─────────────────────────

    @Test
    fun `sin red con entrada guardada CLOCKED_IN ⇒ canWork true`() {
        dao.filas[VENUE to STAFF] = guardada(entryId = "te-1", status = "CLOCKED_IN", clockIn = "2026-10-21T09:30:00")
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns sinRed()

        val vm = crearVm()
        esperarAsistencia(vm)

        assertThat(vm.asistencia.value.turno?.status).isEqualTo(TimeEntryStatus.CLOCKED_IN)
        assertThat(vm.asistencia.value.turno?.id).isEqualTo("te-1")
        assertThat(vm.asistencia.value.turno?.clockInTime).isEqualTo(LocalDateTime.of(2026, 10, 21, 9, 30))
        assertThat(vm.clockInTime.value).isEqualTo("Desde las 09:30")
        assertThat(vm.requireClockInToLogin.value).isTrue()
        assertThat(canWork(vm)).isTrue() // la misma cuenta que hace WelcomeScreen para encender los botones
    }

    @Test
    fun `sin red el servidor que responde 503 o 524 también cuenta como sin red`() {
        dao.filas[VENUE to STAFF] = guardada(status = "CLOCKED_IN")
        for (codigo in listOf(500, 502, 503, 504, 520, 524, 527)) {
            coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns
                kotlin.Result.failure(ApiException.HttpError(codigo, "borde"))
            val vm = crearVm()
            esperarAsistencia(vm)
            assertThat(canWork(vm)).isTrue()
        }
    }

    @Test
    fun `sin red sin entrada guardada ⇒ como hoy`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns sinRed()

        val vm = crearVm()
        esperarAsistencia(vm)

        assertThat(vm.asistencia.value.turno).isNull()
        assertThat(vm.clockInTime.value).isNull()
        assertThat(canWork(vm)).isFalse() // «Registra tu entrada», como antes
    }

    @Test
    fun `con red sin entrada ⇒ borra la guardada`() {
        dao.filas[VENUE to STAFF] = guardada(status = "CLOCKED_IN")
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns kotlin.Result.success(null)

        val vm = crearVm()
        esperarAsistencia(vm)

        assertThat(vm.asistencia.value.turno).isNull()
        assertThat(dao.filas).isEmpty()
    }

    @Test
    fun `con red con entrada ⇒ la guarda para la siguiente vez sin red`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns
            kotlin.Result.success(entrada(id = "te-9", status = TimeEntryStatus.ON_BREAK, clockIn = LocalDateTime.of(2026, 10, 21, 8, 5)))

        val vm = crearVm()
        esperarAsistencia(vm)

        val fila = dao.filas[VENUE to STAFF]
        assertThat(fila?.entryId).isEqualTo("te-9")
        assertThat(fila?.status).isEqualTo("ON_BREAK")
        assertThat(fila?.clockInTime).isEqualTo("2026-10-21T08:05-06:00")

        // y esa fila se lee de vuelta tal cual cuando ya no hay red
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns sinRed()
        val sinRedVm = crearVm()
        esperarAsistencia(sinRedVm)
        assertThat(sinRedVm.asistencia.value.turno?.status).isEqualTo(TimeEntryStatus.ON_BREAK)
        assertThat(sinRedVm.clockInTime.value).isEqualTo("Desde las 08:05")
        assertThat(listOf(motivo(vm), motivo(sinRedVm))).containsExactly("Estás en descanso", "Estás en descanso") // hz:784afc7f:D1
    }

    @Test
    fun `otra persona en la terminal ⇒ no usa la entrada guardada ajena`() {
        dao.filas[VENUE to "staff-ajena"] = guardada(status = "CLOCKED_IN").copy(staffId = "staff-ajena")
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns sinRed()

        val vm = crearVm()
        esperarAsistencia(vm)

        assertThat(vm.asistencia.value.turno).isNull()
        assertThat(canWork(vm)).isFalse()
    }

    @Test
    fun `otro negocio ⇒ no usa la entrada guardada de un negocio anterior`() {
        dao.filas["venue-anterior" to STAFF] = guardada(status = "CLOCKED_IN").copy(venueId = "venue-anterior")
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns sinRed()

        val vm = crearVm()
        esperarAsistencia(vm)

        assertThat(vm.asistencia.value.turno).isNull()
    }

    @Test
    fun `P1 una lectura vieja que llega al final no tapa la salida que se acaba de registrar`() {
        val vieja = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>()
        val preguntada = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } coAnswers { preguntada.complete(Unit); vieja.await() }
        val vm = crearVm()
        runBlocking { withTimeout(10_000) { preguntada.await() } }

        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(null) // ya salió
        vm.refreshAttendance()
        esperarAsistencia(vm)
        vieja.complete(kotlin.Result.success(entrada(id = "te-1", status = TimeEntryStatus.CLOCKED_IN, clockIn = LocalDateTime.of(2026, 10, 21, 9, 30))))
        Thread.sleep(300) // corre en Dispatchers.IO de verdad: se le da tiempo de llegar

        assertThat(vm.asistencia.value.turno).isNull()
        assertThat(dao.filas).isEmpty()
    }

    /** Codex r1 #5: con el SERVIDOR colgado, Inicio dejaba entrar a «Cobrar» a quien acababa de leer «Salida guardada». */
    @Test
    fun `P1 al volver del checador Inicio enseña lo que sabe la terminal sin esperar al SERVIDOR`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(trabajando)
        val vm = crearVm()
        esperarAsistencia(vm)
        assertThat(canWork(vm)).isTrue()

        val colgado = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>().also(sinContestar::add)
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } coAnswers { colgado.await() }
        dao.filas.clear() // la fila de checadas ya anotó su salida
        vm.refreshAttendance()
        esperarA { motivo(vm) == "Registra tu entrada" }
        assertThat(vm.clockInTime.value).isNull()
        assertThat(vm.isAttendanceLoading.value).isFalse() // y no se queda en «Cargando asistencia…»
    }

    /** Codex r2 #4: lo que contestó el SERVIDOR manda; lo guardado no vuelve a encender «Cobrar». */
    @Test
    fun `P1 despues de un no del SERVIDOR, volver al Inicio no enseña lo guardado`() {
        dao.filas[VENUE to STAFF] = guardada(status = "CLOCKED_IN")
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.failure(ApiException.HttpError(403, "sin permiso"))
        val vm = crearVm()
        esperarAsistencia(vm)
        val vistos = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val mira = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch { vm.asistencia.collect { a -> a.turno?.let { vistos += it.id } } }
        val preguntada = kotlinx.coroutines.CompletableDeferred<Unit>()
        val colgado = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>().also(sinContestar::add)
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } coAnswers { preguntada.complete(Unit); colgado.await() }
        vm.refreshAttendance()
        runBlocking { withTimeout(10_000) { preguntada.await() } }
        assertThat(vistos).isEmpty()
        assertThat(canWork(vm)).isFalse()
        mira.cancel()
    }

    /** Dirección r1: ese «no» a una lectura de fondo deja el turno que se veía; la salida recién guardada sí lo apaga. */
    @Test
    fun `P1 despues de un no del SERVIDOR, la salida recien guardada si apaga los botones`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(trabajando)
        val vm = crearVm()
        esperarAsistencia(vm)
        leerDeFondo(vm, kotlin.Result.failure(ApiException.HttpError(403, "sin permiso")))
        assertThat(canWork(vm)).isTrue()
        val colgado = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>().also(sinContestar::add)
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } coAnswers { colgado.await() }
        dao.filas.clear() // la fila de checadas ya anotó su salida
        vm.refreshAttendance()
        esperarA { motivo(vm) == "Registra tu entrada" }
    }

    /** hz:784afc7f:D3: Inicio pregunta solo cada 15 s; lo que se marcó en la tablet se ve sin deslizar y sin que nada parpadee. */
    @Test
    fun `lo que se marca en la tablet llega al Inicio sin decir Cargando`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns kotlin.Result.success(null)
        val vm = crearVm()
        esperarAsistencia(vm)
        assertThat(motivo(vm)).isEqualTo("Registra tu entrada")

        for ((contesta, dice) in listOf(trabajando to null, trabajando.copy(status = TimeEntryStatus.ON_BREAK) to "Estás en descanso", trabajando to null, null to "Registra tu entrada")) {
            assertThat(leerDeFondo(vm, kotlin.Result.success(contesta))).containsExactly(false)
            assertThat(motivo(vm)).isEqualTo(dice)
            assertThat(dao.filas[VENUE to STAFF]?.status).isEqualTo(contesta?.status?.name) // y es lo que dirá si luego se va la red
        }
    }

    @Test
    fun `si la lectura de fondo falla se queda lo que se veia, y lo guardado tambien`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns kotlin.Result.success(trabajando)
        val vm = crearVm()
        esperarAsistencia(vm)
        val guardado = dao.filas.toMap()
        assertThat(guardado).isNotEmpty()

        for ((falla, sinConexion) in listOf(sinRed() to true) + listOf(401, 403, 404, 429, 500, 503).map { kotlin.Result.failure<TimeEntry?>(ApiException.HttpError(it, "falla")) to (it >= 500) }) {
            leerDeFondo(vm, falla)
            assertThat(canWork(vm)).isTrue()
            assertThat(vm.clockInTime.value).isEqualTo("Desde las 09:30")
            assertThat(vm.asistencia.value.sinConexion).isEqualTo(sinConexion) // hz:47a60776:D2: y la tarjeta dice que es lo último que supo
            assertThat(dao.filas).isEqualTo(guardado)
        }
    }

    @Test
    fun `P1 la lectura de fondo no corta la que va en curso, y deslizar si la corta`() {
        val lenta = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>()
        val preguntas = java.util.concurrent.atomic.AtomicInteger()
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } coAnswers { preguntas.incrementAndGet(); lenta.await() }
        val vm = crearVm()
        esperarA { preguntas.get() == 1 }

        runBlocking { withTimeout(10_000) { repeat(3) { vm.ponerAlDiaLaAsistencia() } } } // si cada una cortara a la anterior, con el SERVIDOR lento ninguna terminaría
        Thread.sleep(200)
        assertThat(preguntas.get()).isEqualTo(1)

        lenta.complete(kotlin.Result.success(trabajando))
        esperarAsistencia(vm)
        assertThat(canWork(vm)).isTrue()

        // La de fondo pregunta y se queda esperando; sale en la tablet y desliza: manda la nueva, aunque la vieja sí llegue después.
        val (vieja, _) = leerDeFondoSinRespuesta(vm)
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns kotlin.Result.success(null)
        vm.refreshDashboard()
        esperarA { vm.asistencia.value.turno == null }
        vieja.complete(kotlin.Result.success(trabajando))
        Thread.sleep(300)
        assertThat(motivo(vm)).isEqualTo("Registra tu entrada")
        assertThat(dao.filas).isEmpty()
    }

    /** Que una respuesta vieja no reviva una salida lo cuida la fila de checadas (`ColaDeChecadasTest`). */
    @Test
    fun `al salir del Inicio se suelta la lectura de fondo`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns kotlin.Result.success(trabajando)
        val vm = crearVm()
        esperarAsistencia(vm)
        val (_, inicio) = leerDeFondoSinRespuesta(vm)
        val lectura = lecturaDe(vm)
        inicio.cancel()
        esperarA { lectura.isCancelled }
    }

    /** hz:47a60776:D2 */
    @Test
    fun `lo que sube o se quita de fondo se ve en Inicio sin esperar los 15 segundos`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(null)
        val vm = crearVm()
        esperarAsistencia(vm)
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(trabajando)
        vm.entendido("k1")
        esperarA { vm.asistencia.value.turno?.id == "te-1" }
    }

    /** Codex r4 #8: la confirmación de su propia salida cortaba la lectura que apaga «Cobrar», y la que seguía esperaba al SERVIDOR. */
    @Test
    fun `P1 cuando la fila avisa que algo cambio, Inicio enseña lo que sabe la terminal sin esperar al SERVIDOR`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(trabajando)
        val vm = crearVm()
        esperarAsistencia(vm)
        assertThat(canWork(vm)).isTrue()
        val colgado = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>().also(sinContestar::add)
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } coAnswers { colgado.await() }
        dao.filas.clear() // la fila de checadas ya anotó su salida
        cola.quitar("k1") // y avisa
        esperarA { motivo(vm) == "Registra tu entrada" }
        assertThat(vm.isAttendanceLoading.value).isFalse()
    }

    /** Codex r5 #2: al abrir Inicio, la checada de otra persona avisaba y encendía «Cobrar» con un turno que la terminal todavía no comprobaba. */
    @Test
    fun `P1 antes de la primera respuesta lo guardado no enciende los botones aunque avise la fila`() {
        dao.filas[VENUE to STAFF] = guardada(status = "CLOCKED_IN")
        val contestan = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>().also(sinContestar::add)
        val lecturas = java.util.concurrent.atomic.AtomicInteger()
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } coAnswers { lecturas.incrementAndGet(); contestan.await() }
        val vm = crearVm()
        esperarA { lecturas.get() == 1 }
        cola.quitar("la de otra persona")
        esperarA { lecturas.get() == 2 }
        assertThat(motivo(vm)).isEqualTo("Cargando…")
        contestan.complete(kotlin.Result.failure(ApiException.HttpError(403, "sin permiso")))
        esperarAsistencia(vm)
        assertThat(motivo(vm)).isEqualTo("Registra tu entrada")
    }

    /** hz:47a60776:D2: a quien ya estaba adentro al actualizarse la app le falta la firma. Se pide sola, y sólo donde se checa. */
    @Test
    fun `la firma del checador se pide sola al abrir Inicio si falta, y no en un negocio que no checa`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(null)
        every { secureStorage.getFirmaChecador() } returns null
        pideLaEntrada(false)
        esperarAsistencia(crearVm())
        coVerify(exactly = 0) { authRepository.comprobarMiPin() }

        pideLaEntrada(true)
        crearVm()
        coVerify(timeout = 10_000, exactly = 1) { authRepository.comprobarMiPin() }

        every { secureStorage.getFirmaChecador() } returns "firma"
        esperarAsistencia(crearVm())
        coVerify(exactly = 1) { authRepository.comprobarMiPin() }
    }

    /** Codex r1 #8 */
    @Test
    fun `la firma tambien se pide donde la entrada es opcional, si la persona tiene turno abierto`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(trabajando)
        every { secureStorage.getFirmaChecador() } returns null
        pideLaEntrada(false)
        crearVm()
        coVerify(timeout = 10_000, exactly = 1) { authRepository.comprobarMiPin() }
    }

    /** Codex r2 #6: la entrada se marcó en la tablet con el Inicio de la terminal ya abierto. Si no llega la firma, no se pide en cada lectura. */
    @Test
    fun `P1 la firma se pide cuando la terminal se entera del turno, y una sola vez`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(null)
        every { secureStorage.getFirmaChecador() } returns null
        pideLaEntrada(false)
        val vm = crearVm()
        esperarAsistencia(vm)
        coVerify(exactly = 0) { authRepository.comprobarMiPin() }
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(trabajando)
        vm.refreshDashboard()
        coVerify(timeout = 10_000, exactly = 1) { authRepository.comprobarMiPin() }
        pideLaEntrada(true)
        runBlocking { vm.ponerAlDiaLaAsistencia() }
        coVerify(exactly = 1) { authRepository.comprobarMiPin() }
    }

    /** Codex r1 #4: el dueño lo cambia en Ajustes de la terminal o en el panel; el Inicio no vuelve a nacer. */
    @Test
    fun `si el negocio empieza a pedir la entrada el Inicio se entera, y si deja de pedirla ya no pregunta`() {
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, any()) } returns kotlin.Result.success(null)
        pideLaEntrada(false)
        val vm = crearVm()
        esperarAsistencia(vm)
        runBlocking { vm.ponerAlDiaLaAsistencia() }
        assertThat(motivo(vm)).isNull()
        coVerify(exactly = 0) { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, deFondo = true) }

        pideLaEntrada(true)
        runBlocking { vm.ponerAlDiaLaAsistencia() }
        assertThat(motivo(vm)).isEqualTo("Registra tu entrada")
        coVerify(exactly = 1) { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, deFondo = true) }

        pideLaEntrada(false)
        runBlocking { vm.ponerAlDiaLaAsistencia() }
        assertThat(motivo(vm)).isNull()
        coVerify(exactly = 1) { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, deFondo = true) }
    }

    @Test
    fun `un 403 del servidor es una respuesta, no un sin red ⇒ no resucita la guardada ni la borra`() {
        dao.filas[VENUE to STAFF] = guardada(status = "CLOCKED_IN")
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF) } returns
            kotlin.Result.failure(ApiException.HttpError(403, "sin permiso"))

        val vm = crearVm()
        esperarAsistencia(vm)

        assertThat(vm.asistencia.value.turno).isNull()
        assertThat(dao.filas).hasSize(1)
    }

    // ─────────────── TimeEntryRepositoryImpl: qué falla es «sin red» ───────────────

    private val api: ApiService = mockk()
    private val repo by lazy { TimeEntryRepositoryImpl(api, secureStorage) }

    @Test
    fun `repositorio - un IOException o un timeout es NetworkError y servidorNoContesto`() = runBlocking {
        for (e in listOf(IOException("Unable to resolve host"), SocketTimeoutException("timeout"))) {
            coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any()) } throws e
            val falla = repo.findActiveEntryForStaff(VENUE, STAFF).exceptionOrNull()
            assertThat(falla).isInstanceOf(ApiException.NetworkError::class.java)
            assertThat((falla as ApiException).servidorNoContesto).isTrue()
        }
    }

    @Test
    fun `repositorio - 502 a 504 y 520 a 527 son servidorNoContesto, y conservan el codigo`() = runBlocking {
        for (codigo in listOf(502, 503, 504, 520, 524, 527)) {
            coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any()) } returns
                Response.error(codigo, "".toResponseBody())
            val falla = repo.findActiveEntryForStaff(VENUE, STAFF).exceptionOrNull()
            assertThat(falla).isInstanceOf(ApiException.HttpError::class.java)
            assertThat((falla as ApiException.HttpError).code).isEqualTo(codigo)
            assertThat(falla.servidorNoContesto).isTrue()
        }
    }

    @Test
    fun `repositorio - un 403 o un 500 no son servidorNoContesto`() = runBlocking {
        for (codigo in listOf(400, 403, 500, 501)) {
            coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any()) } returns
                Response.error(codigo, "".toResponseBody())
            val falla = repo.findActiveEntryForStaff(VENUE, STAFF).exceptionOrNull()
            assertThat((falla as ApiException).servidorNoContesto).isFalse()
        }
    }

    /** hz:47a60776:D2, Codex r1 #7 */
    @Test
    fun `repositorio - la hora de entrada es la del negocio`() = runBlocking {
        com.jaac.avoqado_tpv.core.util.VenueTimeZone.invalidateCache()
        every { secureStorage.getVenueTimezone() } returns "America/Cancun"
        val dto = mockk<com.jaac.avoqado_tpv.features.timeclock.data.dto.TimeEntryDto>(relaxed = true) {
            every { clockInTime } returns "2026-10-21T15:30:00Z"
            every { clockOutTime } returns null
            every { status } returns "CLOCKED_IN"
            every { totalHours } returns null
        }
        coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any(), any()) } returns
            Response.success(TimeEntriesListResponseDto(success = true, data = listOf(dto), meta = null))
        try {
            assertThat(repo.findActiveEntryForStaff(VENUE, STAFF).getOrThrow()?.clockInTime).isEqualTo(LocalDateTime.of(2026, 10, 21, 10, 30))
        } finally {
            com.jaac.avoqado_tpv.core.util.VenueTimeZone.invalidateCache()
        }
    }

    /** Codex r1 #2: el SERVIDOR contesta 200 con la lista vacía. El 404 lo da el borde de Render sin servidor detrás (medido el 15-dic). */
    @Test
    fun `repositorio - un 404 no quiere decir que no tenga entrada`() = runBlocking {
        coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any(), any()) } returns
            Response.error(404, "Not Found".toResponseBody())
        for (deFondo in listOf(false, true)) {
            val falla = repo.findActiveEntryForStaff(VENUE, STAFF, deFondo).exceptionOrNull()
            assertThat((falla as ApiException.HttpError).code).isEqualTo(404)
        }
    }

    /** Codex r1 #3: sin «Verificando sesión…», sin salto al PIN y sin «Actualización requerida» por una consulta que nadie pidió. */
    @Test
    fun `repositorio - sólo la de fondo va marcada de segundo plano`() = runBlocking {
        val marcas = mutableListOf<String?>()
        coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any(), captureNullable(marcas)) } returns
            Response.success(TimeEntriesListResponseDto(success = true, data = emptyList(), meta = null))
        repo.findActiveEntryForStaff(VENUE, STAFF)
        repo.findActiveEntryForStaff(VENUE, STAFF, deFondo = true)
        assertThat(marcas).containsExactly(null, "1").inOrder()

        val parametro = ApiService::class.java.methods.first { it.name == "getMyTimeEntries" }.parameterAnnotations
            .flatMap { it.toList() }.filterIsInstance<retrofit2.http.Header>().single()
        assertThat(parametro.value).isEqualTo(com.jaac.avoqado_tpv.core.data.network.interceptors.TokenAuthenticator.SEGUNDO_PLANO)
    }

    /** Codex r1 #6: `Timber.e` es un reporte de Crashlytics; con el SERVIDOR caído serían cuatro por minuto en cada terminal. */
    @Test
    fun `repositorio - una falla del servidor o una lectura cortada no se reportan como error`() = runBlocking {
        val errores = mutableListOf<String>()
        val arbol = object : timber.log.Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { if (priority >= android.util.Log.ERROR) errores += message }
        }
        timber.log.Timber.plant(arbol)
        try {
            for (codigo in listOf(401, 404, 429, 500, 503)) {
                coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any(), any()) } returns Response.error(codigo, "".toResponseBody())
                repo.findActiveEntryForStaff(VENUE, STAFF, deFondo = true)
            }
            val preguntada = kotlinx.coroutines.CompletableDeferred<Unit>()
            coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any(), any()) } coAnswers { preguntada.complete(Unit); kotlinx.coroutines.awaitCancellation() }
            val lectura = launch(Dispatchers.IO) { repo.findActiveEntryForStaff(VENUE, STAFF, deFondo = true) }
            preguntada.await()
            lectura.cancelAndJoin()
        } finally {
            timber.log.Timber.uproot(arbol)
        }
        assertThat(errores).isEmpty()
    }

    @Test
    fun `repositorio - 200 sin entradas activas sigue siendo exito sin entrada`() = runBlocking {
        coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any()) } returns
            Response.success(TimeEntriesListResponseDto(success = true, data = emptyList(), meta = null))
        val r = repo.findActiveEntryForStaff(VENUE, STAFF)
        assertThat(r.isSuccess).isTrue()
        assertThat(r.getOrNull()).isNull()
    }

    // ───────────────────────── ayudas ─────────────────────────

    private fun crearVm(): HomeViewModel = HomeViewModel(
        authRepository = authRepository,
        socketManager = socketManager,
        secureStorage = secureStorage,
        initializationManager = mockk(relaxed = true),
        getMerchantsUseCase = mockk(relaxed = true),
        commandExecutor = mockk(relaxed = true),
        heartbeatRepository = mockk(relaxed = true),
        lockScreenManager = mockk(relaxed = true),
        maintenanceManager = mockk(relaxed = true),
        productRepository = mockk(relaxed = true),
        catalogoGuardado = mockk<CatalogoGuardado>(relaxed = true),
        productCategoryDao = mockk<ProductCategoryDao>(relaxed = true),
        apiService = mockk<ApiService>(relaxed = true),
        connectionEventManager = connectionEventManager,
        terminalConfigRepository = mockk(relaxed = true),
        merchantRepository = mockk(relaxed = true),
        deviceInfoManager = mockk(relaxed = true),
        angelPaySdkGatewayProvider = mockk(relaxed = true),
        angelPayAuthRepositoryProvider = mockk(relaxed = true),
        angelPayAuthRecoveryProvider = mockk(relaxed = true),
        connectionStateManager = connectionStateManager,
        remotePaymentCoordinator = mockk(relaxed = true),
        printerManager = mockk(relaxed = true),
        updateCheckManager = updateCheckManager,
        sessionManager = sessionManager,
        paymentQueueRepository = mockk(relaxed = true),
        paymentQueueStateManager = com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager(),
        observabilityManager = mockk(relaxed = true),
        orderSyncCoordinator = mockk(relaxed = true),
        timeEntryRepository = timeEntryRepository,
        colaDeChecadas = cola,
        tpvSettingsRepository = tpvSettingsRepository,
        actionableSales = actionableSales,
        modulesRepository = mockk(relaxed = true),
        paymentAttemptLedger = mockk(relaxed = true),
    ).also { creados.add(it) }

    /** `_isAttendanceLoading` nace en true y baja a false en el `finally` del fetch (que corre en Dispatchers.IO). */
    private fun esperarAsistencia(vm: HomeViewModel) = runBlocking {
        withTimeout(10_000) { vm.isAttendanceLoading.first { !it } }
    }

    private fun esperarA(ya: () -> Boolean) = runBlocking { withTimeout(10_000) { while (!ya()) kotlinx.coroutines.delay(10) } }

    private val trabajando = entrada(id = "te-1", status = TimeEntryStatus.CLOCKED_IN, clockIn = LocalDateTime.of(2026, 10, 21, 9, 30))

    private fun pideLaEntrada(si: Boolean) =
        every { tpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT.copy(requireClockInToLogin = si)

    private fun lecturaDe(vm: HomeViewModel) =
        HomeViewModel::class.java.getDeclaredField("lecturaDeAsistencia").apply { isAccessible = true }.get(vm) as Job

    /**
     * El Inicio pregunta solo y el SERVIDOR no contesta hasta que se complete lo que regresa. `NonCancellable`: como una respuesta que ya venía
     * en camino, llega aunque la lectura se haya soltado. El Job es el Inicio a la vista.
     */
    private fun leerDeFondoSinRespuesta(vm: HomeViewModel): Pair<kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>, Job> {
        val preguntada = kotlinx.coroutines.CompletableDeferred<Unit>()
        val contesta = kotlinx.coroutines.CompletableDeferred<kotlin.Result<TimeEntry?>>().also { sinContestar += it }
        coEvery { timeEntryRepository.findActiveEntryForStaff(VENUE, STAFF, deFondo = true) } coAnswers {
            preguntada.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { contesta.await() }
        }
        val inicio = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { vm.ponerAlDiaLaAsistencia() }
        runBlocking { withTimeout(10_000) { preguntada.await() } }
        return contesta to inicio
    }

    /** Una lectura de fondo entera, con el SERVIDOR contestando [respuesta]. Regresa todo lo que «Cargando…» valió mientras tanto. */
    private fun leerDeFondo(vm: HomeViewModel, respuesta: kotlin.Result<TimeEntry?>): Set<Boolean> {
        val cargando = java.util.concurrent.ConcurrentHashMap.newKeySet<Boolean>()
        val mira = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch { vm.isAttendanceLoading.collect { cargando += it } }
        val (contesta, inicio) = leerDeFondoSinRespuesta(vm)
        contesta.complete(respuesta)
        runBlocking { withTimeout(10_000) { inicio.join() } }
        mira.cancel()
        return cargando
    }

    /** Lo que decide WelcomeScreen. */
    private fun motivo(vm: HomeViewModel) = motivoDeAsistencia(vm.asistencia.value.turno?.status, vm.requireClockInToLogin.value, vm.isAttendanceLoading.value)
    private fun canWork(vm: HomeViewModel) = motivo(vm) == null

    private fun sinRed() = kotlin.Result.failure<TimeEntry?>(ApiException.NetworkError(IOException("sin red")))

    private fun guardada(entryId: String = "te-1", status: String, clockIn: String? = "2026-10-21T09:30:00") =
        CachedTimeEntryEntity(VENUE, STAFF, entryId, status, clockIn, cachedAt = 1_000L)

    private fun entrada(id: String, status: TimeEntryStatus, clockIn: LocalDateTime) = TimeEntry(
        id = id, staffId = STAFF, staffName = "Empleado", venueId = VENUE, clockInTime = clockIn, clockOutTime = null,
        jobRole = null, totalHours = null as BigDecimal?, breakMinutes = 0, status = status, checkInPhotoUrl = null, breaks = emptyList()
    )

    private companion object {
        const val VENUE = "venue-123"
        const val STAFF = "staff-A"
    }
}
