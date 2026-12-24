package com.jaac.avoqado_tpv.core.data.repository

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.HeartbeatResponseDto
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.domain.models.Heartbeat
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.domain.models.TerminalStatus
import com.jaac.avoqado_tpv.core.util.MemoryInfo
import com.jaac.avoqado_tpv.core.util.NetworkInfo
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.core.util.SystemHealth
import com.jaac.avoqado_tpv.features.cobropropio.DuenoDelLector
import com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * hz:77a30fe8:D2: el latido dice si la sucursal opera. Con «no», la terminal apaga los cobros y lo recuerda (también sin red y tras reiniciar);
 * con «sí», vuelve sola. Lo que no lo dice —un SERVIDOR anterior, un latido que falla, otra sucursal— no cambia nada. Con el almacén real, sin
 * su cifrado (no existe en la JVM), y el JSON pasa por Gson: ahí un `Boolean` que no viene valdría `false`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class HeartbeatRepositorySucursalSuspendidaTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = context.getSharedPreferences("sucursal-suspendida", Context.MODE_PRIVATE)
    private fun almacen() = SecureStorage(context).also {
        SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }.set(it, lazyOf(prefs))
    }

    private val storage = almacen()
    private val api = mockk<ApiService>()
    private val socket = mockk<SocketManager>(relaxed = true)
    private val repo = HeartbeatRepository(
        api, storage, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), { mockk(relaxed = true) },
        mockk { every { dueno } returns DuenoDelLector.SDK }, { socket },
    )
    private val latido = Heartbeat(
        terminalId = "N860W000001", timestamp = "2026-12-23T06:00:00Z", status = TerminalStatus.values().first(),
        version = "2.24.0", versionCode = 22400,
        systemInfo = SystemHealth("Android", "Android 11", "N86", "Nexgo", 80, true, 4f, MemoryInfo(512, 256, 256), 1_000L),
        networkInfo = NetworkInfo(NetworkType.WIFI, isMetered = false, isConnected = true, signalStrength = 4),
    )

    @Before
    fun setUp() {
        storage.saveVenueId("v1")
        every { socket.isCurrentlyConnected() } returns true
    }

    /** Un latido bueno con [venue] tal como llega por la red (`null` = el campo no viene). */
    private fun late(venue: String?) = runBlocking {
        val json = """{"success":true,"message":"OK","serverStatus":null,"timestamp":"t","pendingCommands":[]${venue?.let { ""","venue":$it""" } ?: ""}}"""
        coEvery { api.sendHeartbeat(any()) } returns Response.success(Gson().fromJson(json, HeartbeatResponseDto::class.java))
        assertThat(repo.sendHeartbeat(latido)).isInstanceOf(Result.Success::class.java)
    }

    private val suspendida = """{"id":"v1","operational":false}"""
    private val activa = """{"id":"v1","operational":true}"""

    @Test
    fun `no opera - se apagan los cobros y se recuerda al reiniciar la app sin internet`() {
        late(suspendida)
        assertThat(storage.sucursalSuspendida()).isTrue()
        assertThat(storage.sucursalSuspendidaId.value).isEqualTo("v1")
        assertThat(almacen().sucursalSuspendida()).isTrue()
    }

    @Test
    fun `vuelve a operar - se prenden solos`() {
        late(suspendida)
        late(activa)
        assertThat(storage.sucursalSuspendida()).isFalse()
        assertThat(storage.sucursalSuspendidaId.value).isNull()
        assertThat(almacen().sucursalSuspendida()).isFalse()
    }

    @Test
    fun `un SERVIDOR que no lo dice no cambia nada, ni apaga ni prende`() {
        for (venue in listOf(null, "null", "{}", """{"id":"v1"}""", """{"operational":false}""")) {
            late(venue)
            assertThat(storage.sucursalSuspendida()).isFalse()
        }
        late(suspendida)
        for (venue in listOf(null, "null", "{}", """{"id":"v1"}""", """{"operational":true}""")) {
            late(venue)
            assertThat(storage.sucursalSuspendida()).isTrue()
        }
    }

    @Test
    fun `lo de otra sucursal no cuenta`() {
        late("""{"id":"v2","operational":false}""")
        assertThat(storage.sucursalSuspendida()).isFalse()
        late(suspendida)
        late("""{"id":"v2","operational":true}""")
        assertThat(storage.sucursalSuspendida()).isTrue()
        // La terminal se activa en otra sucursal: lo guardado era de la anterior.
        storage.saveVenueId("v2")
        assertThat(storage.sucursalSuspendida()).isFalse()
    }

    @Test
    fun `un latido que falla no apaga ni prende`() = runBlocking<Unit> {
        late(suspendida)
        coEvery { api.sendHeartbeat(any()) } returns Response.error(500, "".toResponseBody(null))
        repo.sendHeartbeat(latido)
        coEvery { api.sendHeartbeat(any()) } throws java.io.IOException("sin red")
        repo.sendHeartbeat(latido)
        assertThat(storage.sucursalSuspendida()).isTrue()
    }

    /** Hallazgo 7: con la sucursal suspendida el SERVIDOR le niega la entrada al canal en vivo, y Socket.IO no lo reintenta solo. */
    @Test
    fun `al volver a operar se reconecta el canal en vivo si se cayo, y sólo entonces`() {
        every { socket.isCurrentlyConnected() } returns false
        late(activa)
        verify(exactly = 0) { socket.reconnectWithFreshToken() } // nunca estuvo suspendida: el latido de siempre no lo toca
        late(suspendida)
        verify(exactly = 0) { socket.reconnectWithFreshToken() }
        late(activa)
        late(activa)
        verify(exactly = 1) { socket.reconnectWithFreshToken() }
    }

    @Test
    fun `al volver a operar con el canal en vivo conectado no se corta`() {
        late(suspendida)
        late(activa)
        verify(exactly = 0) { socket.reconnectWithFreshToken() }
    }

    @Test
    fun `si reconectar truena, el latido sigue bien y los cobros ya se prendieron`() {
        every { socket.isCurrentlyConnected() } throws IllegalStateException("socket")
        late(suspendida)
        late(activa)
        assertThat(storage.sucursalSuspendida()).isFalse()
    }

    @Test
    fun `el texto que ven el MESERO y la CAJERA`() {
        assertThat(PermisoDeCobrar.motivoDeSucursal(suspendida = false)).isNull()
        assertThat(PermisoDeCobrar.motivoDeSucursal(suspendida = true)).isEqualTo("Sucursal suspendida: no se puede cobrar. Avísale al dueño.")
        assertThat(PermisoDeCobrar.INSIGNIA_SUSPENDIDA).isEqualTo("Suspendida")
    }
}
