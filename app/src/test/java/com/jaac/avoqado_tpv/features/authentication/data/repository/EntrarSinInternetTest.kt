package com.jaac.avoqado_tpv.features.authentication.data.repository

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.interceptors.RespuestaAjenaException
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.authentication.data.dto.AuthResponseDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.RefreshTokenResponseDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.StaffMemberDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.StaffPermissionsData
import com.jaac.avoqado_tpv.features.authentication.data.dto.StaffPermissionsResponse
import com.jaac.avoqado_tpv.features.authentication.data.dto.VenueInfoDto
import com.jaac.avoqado_tpv.features.authentication.data.local.PersonasRecordadas
import com.jaac.avoqado_tpv.features.authentication.domain.models.AuthResponse
import com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException

/**
 * hz:5930cb52:D1 (founder, 29-dic, «A»): sin internet, a la terminal entra quien ya entró en ella con su PIN. El almacén y los permisos son los
 * de verdad (sin el cifrado, que no existe en la JVM); sólo el SERVIDOR es de mentira.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class EntrarSinInternetTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs: SharedPreferences = context.getSharedPreferences("entrar-sin-internet", Context.MODE_PRIVATE)
    private val almacen = SecureStorage(context).also {
        SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }.set(it, lazyOf(prefs))
    }
    private val api = mockk<ApiService>(relaxed = true)
    private val apiDeFondo = mockk<ApiService>(relaxed = true)
    private val funciones = mockk<ModulesRepository>(relaxed = true)
    private var reloj = 1_800_000_000_000L
    private val personas = PersonasRecordadas(almacen).also { it.ahora = { reloj } }
    private val permisos = PermissionsRepository(api, almacen, personas)
    private val repo = AuthRepository(
        api, almacen, mockk(relaxed = true), permisos, funciones, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), apiDeFondo, personas,
    )

    private val sinInternet = "Sin internet sólo entra quien ya entró antes en esta terminal con su PIN."
    private val espera = "Espera 30 segundos y vuelve a intentar."

    @Before
    fun activada() {
        almacen.saveSerialNumber("AVQD-1")
        almacen.saveVenueId(VENUE)
        almacen.saveVenueName("Nombre de hoy")
    }

    private fun entrada(quien: String, puesto: String = "WAITER", vuelta: Int = 1) = AuthResponseDto(
        accessToken = "token-$quien-$vuelta", refreshToken = "refresh-$quien-$vuelta", expiresIn = 2_592_000, tokenType = "Bearer",
        staffId = quien, venueId = VENUE, role = puesto, permissions = listOf("crudo:$quien"),
        staff = StaffMemberDto(quien, quien, "Ruiz", null, null, null, null, true),
        venue = VenueInfoDto(VENUE, "Nombre de la entrada", null, null, null, null, "ACTIVE"),
        correlationId = "c", issuedAt = "2026-12-29T00:00:00Z", firmaDeAutor = "autor-$quien", firmaChecador = "checador-$quien", pinVersion = "sv-$quien:1",
    )

    private fun <T> rechaza(codigo: Int, mensaje: String = "no"): Response<T> =
        Response.error(codigo, """{"message":"$mensaje"}""".toResponseBody("application/json".toMediaTypeOrNull()))

    private fun lista(quien: String, suyos: List<String>, puesto: String = "WAITER", pinVersion: String? = "sv-$quien:1") =
        Response.success(StaffPermissionsResponse(true, StaffPermissionsData(quien, VENUE, puesto, suyos, pinVersion)))

    private fun elPinContesta(respuesta: suspend () -> Response<AuthResponseDto>) = coEvery { api.loginWithPin(VENUE, any()) } coAnswers { respuesta() }
    private fun losPermisosSon(respuesta: () -> Response<StaffPermissionsResponse>) = coEvery { api.getStaffPermissions(any(), any()) } answers { respuesta() }
    private fun sinRed() { elPinContesta { throw IOException("sin red") }; losPermisosSon { throw IOException("sin red") } }

    private suspend fun teclea(pin: String) = repo.loginWithPin(pin, VENUE, conMemoria = true)
    private fun Result<AuthResponse>.texto() = (this as Result.Error).exception.userMessage

    /** Entra con internet, baja su lista y sale. */
    private suspend fun entroYSalio(quien: String, pin: String, suyos: List<String> = listOf("orders:read"), puesto: String = "WAITER") {
        elPinContesta { Response.success(entrada(quien, puesto)) }
        losPermisosSon { lista(quien, suyos, puesto) }
        assertTrue(teclea(pin) is Result.Success)
        repo.logout()
    }

    private suspend fun recuerdaA(pin: String): Boolean { sinRed(); return (teclea(pin) is Result.Success).also { repo.logout(); personas.acierto() } }

    // ── Entrar de memoria ────────────────────────────────────────────────────

    @Test
    fun `P1 quien ya entro ahi entra sin internet con SU sesion y sus permisos`() = runTest {
        entroYSalio("ana", "1234", listOf("orders:read", "payments:refund"), "MANAGER")
        assertFalse(repo.isAuthenticated())
        sinRed()

        val entro = teclea("1234") as Result.Success

        assertEquals("ana", entro.data.staffId)
        assertEquals("token-ana-1", almacen.getToken())
        assertEquals("refresh-ana-1", almacen.getRefreshToken())
        assertEquals("autor-ana", almacen.getFirmaDeAutor())
        assertEquals("checador-ana", almacen.getFirmaChecador())
        assertEquals("ana", almacen.getStaffId())
        assertEquals("ana Ruiz", almacen.getStaffName())
        assertEquals("MANAGER", almacen.getRole()?.name)
        assertEquals("1234", almacen.getStaffPin())
        assertEquals(setOf("orders:read", "payments:refund"), permisos.ultimaListaGuardada())
        assertEquals(1, permisos.vecesRepuesta) // con esto Mesas sabe que volvió a entrar
        assertTrue(almacen.abreEnInicio())
        verify(exactly = 0) { funciones.clearCache() } // son del negocio: sin ellas vería otra bienvenida
    }

    @Test
    fun `P1 sale Ana y entra Beto sin internet, no queda nada de Ana`() = runTest {
        entroYSalio("beto", "5678", listOf("orders:read"))
        entroYSalio("ana", "1234", listOf("payments:refund"), "MANAGER")
        sinRed()

        assertTrue(teclea("5678") is Result.Success)

        assertEquals("beto", almacen.getStaffId())
        assertEquals("token-beto-1", almacen.getToken())
        assertEquals("autor-beto", almacen.getFirmaDeAutor())
        assertEquals("WAITER", almacen.getRole()?.name)
        assertEquals(setOf("orders:read"), permisos.ultimaListaGuardada())
        assertEquals(listOf("crudo:beto"), almacen.getPermissions())
    }

    @Test
    fun `los datos del negocio que la terminal ya tiene no se regresan a los del dia que entro`() = runTest {
        entroYSalio("ana", "1234")
        almacen.saveVenueName("Nombre nuevo")
        almacen.saveVenueStatus(com.jaac.avoqado_tpv.features.authentication.domain.models.VenueStatus.PENDING_ACTIVATION)
        sinRed()
        val entro = teclea("1234") as Result.Success
        assertEquals("Nombre nuevo", almacen.getVenueName())
        assertEquals(almacen.getVenueStatus(), entro.data.venue.status) // LoginViewModel lo vuelve a escribir
    }

    @Test
    fun `P1 un PIN que nadie ha usado ahi no entra, y tras tres seguidos ni el bueno por 30 segundos`() = runTest {
        entroYSalio("ana", "1234")
        sinRed()
        repeat(3) { assertEquals(sinInternet, teclea("000$it").texto()) }
        assertEquals(espera, teclea("0009").texto())
        assertEquals(espera, teclea("1234").texto())
        assertNull(almacen.getToken())
        reloj += 31_000
        assertTrue(teclea("1234") is Result.Success)
    }

    @Test
    fun `con internet la espera no frena a nadie`() = runTest {
        entroYSalio("ana", "1234")
        sinRed()
        repeat(4) { teclea("0000") }
        elPinContesta { Response.success(entrada("ana", vuelta = 2)) }
        assertTrue(teclea("1234") is Result.Success)
        assertFalse(personas.debeEsperar())
    }

    // ── Qué es «no contestó» ─────────────────────────────────────────────────

    @Test
    fun `P1 si contesta otro que no es Avoqado, o el SERVIDOR esta caido, entra de memoria`() = runTest {
        entroYSalio("ana", "1234")
        val nadie: List<suspend () -> Response<AuthResponseDto>> = listOf(
            { throw RespuestaAjenaException(404) }, // el borde de Render, el WiFi de un hotel
            { throw com.google.gson.JsonSyntaxException("<html>") },
            { rechaza(500) }, { rechaza(502) }, { rechaza(503) },
        )
        nadie.forEachIndexed { i, contesta ->
            elPinContesta(contesta)
            assertTrue("caso $i", teclea("1234") is Result.Success)
            repo.logout()
        }
    }

    @Test
    fun `con el SERVIDOR caido, a quien no conoce le dice el error del SERVIDOR, no que falta internet`() = runTest {
        elPinContesta { rechaza(500, "Error interno") }
        assertEquals("Error interno", teclea("1234").texto())
    }

    @Test
    fun `P1 con el SERVIDOR mudo entra a los 8 segundos y lo que conteste despues no cambia nada`() = runTest {
        entroYSalio("ana", "1234")
        val muda = CompletableDeferred<Response<AuthResponseDto>>()
        elPinContesta { muda.await() }
        assertTrue(teclea("1234") is Result.Success)
        assertEquals("a los 8 segundos", 8_000L, testScheduler.currentTime)
        muda.complete(Response.success(entrada("beto"))); runCurrent()
        assertEquals("token-ana-1", almacen.getToken())
        assertEquals("ana", almacen.getStaffId())
    }

    @Test
    fun `P1 si no lo conoce y el SERVIDOR va lento, lo espera y entra con internet`() = runTest {
        elPinContesta { delay(12_000); Response.success(entrada("ana")) }
        losPermisosSon { lista("ana", listOf("orders:read")) }
        assertTrue(teclea("1234") is Result.Success)
        assertEquals("token-ana-1", almacen.getToken())
    }

    @Test
    fun `P1 si cancelan la entrada no se mete nadie`() = runTest {
        entroYSalio("ana", "1234")
        elPinContesta { awaitCancellation() }
        val entrando = async { teclea("1234") }
        runCurrent()
        entrando.cancelAndJoin()
        assertNull(almacen.getToken())
    }

    // ── Cuando Avoqado dice que no ───────────────────────────────────────────

    @Test
    fun `P1 PIN incorrecto olvida ese PIN y a nadie mas`() = runTest {
        entroYSalio("ana", "1234"); entroYSalio("beto", "5678")
        elPinContesta { rechaza(404, "Pin Incorrecto") }
        assertEquals("Pin Incorrecto", teclea("1234").texto())
        assertFalse(recuerdaA("1234"))
        assertTrue(recuerdaA("5678"))
    }

    @Test
    fun `P1 si rechaza a la terminal o a la sucursal olvida a todas`() = runTest {
        for (codigo in listOf(401, 409)) {
            entroYSalio("ana", "1234"); entroYSalio("beto", "5678")
            elPinContesta { rechaza(codigo, "Terminal desactivada") }
            assertEquals("Terminal desactivada", teclea("0000").texto())
            assertFalse("$codigo", recuerdaA("1234"))
            assertFalse("$codigo", recuerdaA("5678"))
        }
    }

    @Test
    fun `demasiados intentos no entra ni olvida a nadie`() = runTest {
        entroYSalio("ana", "1234")
        elPinContesta { rechaza(429) }
        assertTrue(teclea("1234") is Result.Error)
        assertTrue(recuerdaA("1234"))
    }

    // ── A quién no se recuerda ───────────────────────────────────────────────

    @Test
    fun `P1 a un SUPERADMIN no se le recuerda`() = runTest {
        entroYSalio("jefe", "9999", puesto = "SUPERADMIN")
        assertFalse(recuerdaA("9999"))
    }

    @Test
    fun `P1 retirada o con la sucursal suspendida nadie entra de memoria, y al volver a operar si`() = runTest {
        entroYSalio("ana", "1234")
        almacen.guardarSucursalSuspendida(VENUE)
        assertFalse(recuerdaA("1234"))
        almacen.guardarSucursalSuspendida(null)
        assertTrue(recuerdaA("1234"))
        almacen.marcarRetirada()
        assertFalse(recuerdaA("1234"))
    }

    @Test
    fun `los dialogos del kiosco siguen como hoy, sin memoria`() = runTest {
        entroYSalio("ana", "1234")
        sinRed()
        assertTrue((repo.loginWithPin("1234", VENUE) as Result.Error).exception is ApiException.NetworkError)
        assertNull(almacen.getToken())
    }

    // ── Los permisos ─────────────────────────────────────────────────────────

    @Test
    fun `P1 el permiso que le dieron despues de entrar sigue al volver a entrar sin internet`() = runTest {
        elPinContesta { Response.success(entrada("ana")) }
        losPermisosSon { lista("ana", listOf("orders:read")) }
        teclea("1234")
        losPermisosSon { lista("ana", listOf("orders:read", "payments:refund"), "CASHIER") }
        permisos.getPermissions(forceRefresh = true) // Inicio
        repo.logout()
        sinRed()
        teclea("1234")
        assertEquals(setOf("orders:read", "payments:refund"), permisos.ultimaListaGuardada())
        assertEquals("CASHIER", almacen.getRole()?.name)
    }

    @Test
    fun `P1 si se cae la red antes de bajar sus permisos conserva los de la vez pasada`() = runTest {
        entroYSalio("ana", "1234", listOf("payments:refund"))
        elPinContesta { Response.success(entrada("ana", vuelta = 2)) }
        losPermisosSon { throw IOException("se cayó") }
        teclea("1234")
        assertEquals(setOf("payments:refund"), permisos.ultimaListaGuardada()) // también en esta entrada: la aceptó el SERVIDOR y su lista ya no llegó
        repo.logout()
        sinRed()
        teclea("1234")
        assertEquals("token-ana-2", almacen.getToken())
        assertEquals(setOf("payments:refund"), permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 si la dieron de baja y se sabe al cargar Inicio, no queda guardada`() = runTest {
        for (dice in listOf<() -> Response<StaffPermissionsResponse>>({ rechaza(403) }, { lista("ana", emptyList()) })) {
            elPinContesta { Response.success(entrada("ana")) }
            losPermisosSon(dice)
            teclea("1234"); repo.logout()
            assertFalse(recuerdaA("1234"))
        }
    }

    // ── Apagones y respuestas tardías ────────────────────────────────────────

    @Test
    fun `P1 si se apaga a medio entrar, abre en el PIN o abre completa`() = runTest {
        entroYSalio("ana", "1234", listOf("payments:refund"))
        sinRed()
        val fotos = mutableListOf<Map<String, *>>()
        val oyente = SharedPreferences.OnSharedPreferenceChangeListener { p, _ -> fotos += p.all.toMap() }
        prefs.registerOnSharedPreferenceChangeListener(oyente)
        teclea("1234")
        prefs.unregisterOnSharedPreferenceChangeListener(oyente)

        val conSesion = fotos.filter { it["session_token"] != null }
        assertTrue(conSesion.isNotEmpty())
        for (foto in conSesion) {
            assertEquals("ana", foto["staff_id"])
            assertEquals("WAITER", foto["staff_role"])
            assertEquals("1234", foto["staff_pin"])
            assertNotNull(foto["permissions_cache"])
        }
    }

    @Test
    fun `P1 Ana sale, vuelve a entrar sin internet y llega la renovacion de antes, sigue adentro`() = runTest {
        elPinContesta { Response.success(entrada("ana")) }
        losPermisosSon { lista("ana", listOf("orders:read")) }
        teclea("1234")
        val renovando = CompletableDeferred<Response<RefreshTokenResponseDto>>()
        coEvery { api.refreshToken(VENUE, any()) } coAnswers { renovando.await() }
        val renovacion = async { repo.refreshAccessToken() }
        runCurrent()
        repo.logout()
        sinRed()
        teclea("1234")
        renovando.complete(rechaza(503))
        renovacion.await()
        assertEquals("ana", almacen.getStaffId())
        assertEquals("token-ana-1", almacen.getToken())
    }

    // ── Mientras hay internet, se pregunta por las guardadas ─────────────────

    private val cuarto = 15 * 60_000L
    private fun deFondoContesta(quien: String, vuelta: Int = 1, respuesta: suspend () -> Response<StaffPermissionsResponse>) =
        coEvery { apiDeFondo.getStaffPermissions("Bearer token-$quien-$vuelta", "1") } coAnswers { respuesta() }
    private fun preguntasPor(quien: String, veces: Int) = coVerify(exactly = veces) { apiDeFondo.getStaffPermissions("Bearer token-$quien-1", "1") }

    @Test
    fun `P1 olvida a quien dieron de baja y a quien le cambiaron el PIN, y no toca a quien esta adentro`() = runTest {
        for (q in listOf("ana" to "1111", "beto" to "2222", "caro" to "3333", "dani" to "4444")) entroYSalio(q.first, q.second)
        elPinContesta { Response.success(entrada("ana")) }; losPermisosSon { lista("ana", listOf("orders:read")) }
        teclea("1111")
        deFondoContesta("ana") { lista("ana", emptyList()) } // de baja, y es quien está adentro
        deFondoContesta("beto") { rechaza(403) }
        deFondoContesta("caro") { lista("caro", listOf("orders:read"), pinVersion = "sv-caro:2") }
        deFondoContesta("dani") { lista("dani", listOf("tpv-payments:create"), "CASHIER") }

        repo.alLatido(ahora = 0L)

        assertEquals("sigue adentro, como hoy", "token-ana-1", almacen.getToken())
        repo.logout()
        assertFalse(recuerdaA("1111"))
        assertFalse(recuerdaA("2222"))
        assertFalse(recuerdaA("3333"))
        sinRed(); teclea("4444")
        assertEquals(setOf("tpv-payments:create"), permisos.ultimaListaGuardada())
        assertEquals("CASHIER", almacen.getRole()?.name)
    }

    @Test
    fun `P1 pregunta aunque no haya nadie adentro, y cada 15 minutos`() = runTest {
        entroYSalio("ana", "1234")
        deFondoContesta("ana") { lista("ana", listOf("orders:read")) }
        repo.alLatido(ahora = 0L)
        repo.alLatido(ahora = 30_000L)
        repo.alLatido(ahora = cuarto - 1)
        preguntasPor("ana", 1)
        repo.alLatido(ahora = cuarto)
        preguntasPor("ana", 2)
    }

    @Test
    fun `P1 si se cae a la mitad no olvida a nadie y vuelve a preguntar en el siguiente latido`() = runTest {
        entroYSalio("ana", "1234"); entroYSalio("beto", "5678")
        for (falla in listOf<suspend () -> Response<StaffPermissionsResponse>>({ throw IOException("sin red") }, { rechaza(500) }, { rechaza(426) }, { rechaza(429) })) {
            deFondoContesta("ana", respuesta = falla)
            repo.alLatido(ahora = 0L)
        }
        preguntasPor("ana", 4)
        preguntasPor("beto", 0)
        assertTrue(recuerdaA("1234"))
        assertTrue(recuerdaA("5678"))
    }

    @Test
    fun `P1 si vuelve a entrar con internet mientras se pregunta, la respuesta vieja no le cambia nada`() = runTest {
        entroYSalio("ana", "1234")
        val vieja = CompletableDeferred<Response<StaffPermissionsResponse>>()
        deFondoContesta("ana") { vieja.await() }
        val latido = async { repo.alLatido(ahora = 0L) }
        runCurrent()
        elPinContesta { Response.success(entrada("ana", vuelta = 2)) }; losPermisosSon { lista("ana", listOf("payments:refund")) }
        teclea("1234"); repo.logout()
        vieja.complete(rechaza(403)); latido.await()
        sinRed(); teclea("1234")
        assertEquals("token-ana-2", almacen.getToken())
        assertEquals(setOf("payments:refund"), permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 un permiso que Inicio bajo mientras el latido preguntaba no se pierde con la respuesta vieja`() = runTest {
        elPinContesta { Response.success(entrada("ana")) }; losPermisosSon { lista("ana", listOf("orders:read")) }
        teclea("1234")
        val vieja = CompletableDeferred<Response<StaffPermissionsResponse>>()
        deFondoContesta("ana") { vieja.await() }
        val latido = async { repo.alLatido(ahora = 0L) }
        runCurrent()
        losPermisosSon { lista("ana", listOf("orders:read", "tpv-payments:create")) }
        permisos.getPermissions(forceRefresh = true)
        vieja.complete(lista("ana", listOf("orders:read"))); latido.await()
        repo.logout()
        sinRed(); teclea("1234")
        assertEquals(setOf("orders:read", "tpv-payments:create"), permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 lo que el latido pregunto despues de Inicio es mas nuevo aunque la vuelta empezara antes`() = runTest {
        entroYSalio("ana", "1234")
        elPinContesta { Response.success(entrada("beto")) }; losPermisosSon { lista("beto", listOf("orders:read")) }
        teclea("5678")
        val deAna = CompletableDeferred<Response<StaffPermissionsResponse>>()
        deFondoContesta("ana") { deAna.await() }
        deFondoContesta("beto") { lista("beto", listOf("orders:read", "tpv-payments:create", "tables:pay-any")) }
        val latido = async { repo.alLatido(ahora = 0L) }
        runCurrent() // la vuelta ya empezó y espera a Ana
        losPermisosSon { lista("beto", listOf("orders:read", "tpv-payments:create")) }
        permisos.getPermissions(forceRefresh = true)
        deAna.complete(lista("ana", listOf("orders:read"))); latido.await()
        repo.logout()
        sinRed(); teclea("5678")
        assertEquals(setOf("orders:read", "tpv-payments:create", "tables:pay-any"), permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 una respuesta de Inicio que llega tarde no pisa lo que el latido supo despues`() = runTest {
        elPinContesta { Response.success(entrada("ana")) }; losPermisosSon { lista("ana", listOf("orders:read")) }
        teclea("1234")
        val vieja = CompletableDeferred<Response<StaffPermissionsResponse>>()
        coEvery { api.getStaffPermissions(any(), any()) } coAnswers { vieja.await() }
        val inicio = async { permisos.getPermissions(forceRefresh = true) }
        runCurrent()
        deFondoContesta("ana") { lista("ana", listOf("orders:read", "tpv-payments:create")) }
        repo.alLatido(ahora = 0L)
        vieja.complete(lista("ana", listOf("orders:read"))); inicio.await()
        repo.logout()
        sinRed(); teclea("1234")
        assertEquals(setOf("orders:read", "tpv-payments:create"), permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 si el SERVIDOR la acepta cuando la terminal todavia creia suspendida la sucursal, se le recuerda`() = runTest {
        almacen.guardarSucursalSuspendida(VENUE)
        entroYSalio("ana", "1234")
        assertFalse(recuerdaA("1234"))
        almacen.guardarSucursalSuspendida(null) // el siguiente latido
        assertTrue(recuerdaA("1234"))
    }

    // ── Las otras puertas por las que el SERVIDOR dice algo de ella (Codex r3) ──

    /** Adentro con internet, con su PIN guardado como lo deja LoginViewModel. */
    private suspend fun estaAdentro(quien: String, pin: String, suyos: List<String>) {
        elPinContesta { Response.success(entrada(quien)) }; losPermisosSon { lista(quien, suyos) }
        assertTrue(teclea(pin) is Result.Success)
        almacen.saveStaffPin(pin)
    }

    @Test
    fun `P1 al checar, el SERVIDOR vuelve a aceptar su PIN y sin internet entra con ese puesto y esa sesion`() = runTest {
        estaAdentro("ana", "1234", listOf("orders:read"))
        elPinContesta { Response.success(entrada("ana", "ADMIN", vuelta = 2)) }
        assertTrue(repo.comprobarMiPin().isSuccess)
        repo.logout()
        sinRed(); teclea("1234")
        assertEquals("ADMIN", almacen.getRole()?.name)
        assertEquals("token-ana-2", almacen.getToken())
        assertEquals(setOf("orders:read"), permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 si al checar el SERVIDOR dice que ese PIN ya no es suyo, sin internet ya no entra`() = runTest {
        for (contesta in listOf(rechaza<AuthResponseDto>(404), Response.success(entrada("beto")))) {
            estaAdentro("ana", "1234", listOf("orders:read"))
            elPinContesta { contesta }
            assertTrue(repo.comprobarMiPin().isFailure)
            repo.logout()
            assertFalse(recuerdaA("1234"))
        }
    }

    @Test
    fun `P1 tras un permiso rechazado, la lista que el latido baja despues si vale sin internet`() = runTest {
        estaAdentro("ana", "1234", listOf("tpv-orders:comp", "tables:pay-any"))
        PermissionsRepository.invalidarListaTrasRechazo(almacen, VENUE, "ana")
        deFondoContesta("ana") { lista("ana", listOf("tables:pay-any")) }
        repo.alLatido(ahora = 0L)
        assertNull(permisos.ultimaListaGuardada()) // a quien está adentro no se le toca
        repo.logout()
        sinRed(); teclea("1234")
        assertEquals(setOf("tables:pay-any"), permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 una lista pedida antes del rechazo no lo levanta aunque llegue despues`() = runTest {
        estaAdentro("ana", "1234", listOf("tpv-orders:comp", "tables:pay-any"))
        val vieja = CompletableDeferred<Response<StaffPermissionsResponse>>()
        deFondoContesta("ana") { vieja.await() }
        val latido = async { repo.alLatido(ahora = 0L) }
        runCurrent()
        PermissionsRepository.invalidarListaTrasRechazo(almacen, VENUE, "ana")
        vieja.complete(lista("ana", listOf("tpv-orders:comp", "tables:pay-any"))); latido.await()
        repo.logout()
        sinRed(); teclea("1234")
        assertNull(permisos.ultimaListaGuardada())
    }

    @Test
    fun `P1 si checo mientras el latido preguntaba por ella, vuelve a preguntar en el siguiente`() = runTest {
        estaAdentro("ana", "1234", listOf("orders:read"))
        val vieja = CompletableDeferred<Response<StaffPermissionsResponse>>()
        deFondoContesta("ana") { vieja.await() }
        val latido = async { repo.alLatido(ahora = 0L) }
        runCurrent()
        elPinContesta { Response.success(entrada("ana", vuelta = 2)) }
        assertTrue(repo.comprobarMiPin().isSuccess)
        val deHoy = lista("ana", listOf("orders:read", "tables:pay-any"))
        vieja.complete(deHoy); latido.await() // contestó por la sesión de antes: no vale, pero tampoco cuenta como ya preguntado
        deFondoContesta("ana", vuelta = 2) { deHoy }
        repo.alLatido(ahora = 30_000L)
        repo.logout()
        sinRed(); teclea("1234")
        assertEquals("token-ana-2", almacen.getToken())
        assertEquals(setOf("orders:read", "tables:pay-any"), permisos.ultimaListaGuardada())
    }

    private companion object { const val VENUE = "venue-1" }
}
