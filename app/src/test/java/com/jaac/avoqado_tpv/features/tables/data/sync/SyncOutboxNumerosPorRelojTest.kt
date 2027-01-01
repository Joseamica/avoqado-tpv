package com.jaac.avoqado_tpv.features.tables.data.sync

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/** Un aparato sin hora (1970): la cola cuenta 1, 2, 3… como antes de D7. Para probar lo que depende de números chicos, como el respaldo de D6. */
internal val SIN_HORA get() = RelojDeLaCola().apply { ahora = { 0L } }

/**
 * hz:72be07e6:D7: una app reinstalada numera ARRIBA de todo lo que mandó la anterior, porque el número sale del reloj y no de contar desde 1.
 *
 * Visto en la N86 (24-dic): instalación nueva, el SERVIDOR ya había visto hasta el 11 de esa terminal y sin internet se juntaron 33
 * movimientos. Al volver la red rechazó 14, entre ellos el cobro en efectivo de la primera cuenta. Room real bajo Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SyncOutboxNumerosPorRelojTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val secureStorage = mockk<SecureStorage>().also { every { it.getSerialNumber() } returns "NEXGO-1"; every { it.getFirmaDeAutor() } returns null }
    private val api = mockk<TablesApiService>()
    private val abiertas = mutableListOf<AvoqadoDatabase>()
    private var hora = HOY
    private var visto = 0L
    private var envios = 0

    @After
    fun cerrar() = abiertas.forEach { it.close() }

    /** Una app recién instalada: base vacía, el mismo serial. */
    private inner class Instalacion {
        val dao = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
            .also { abiertas += it }.syncIntentDao()
        val outbox = SyncOutbox(
            dao, api, secureStorage, shiftRepository = legacyShiftBoundaryFixture(),
            reloj = RelojDeLaCola().apply { ahora = { hora } },
        )

        suspend fun encola(type: String = SyncIntentTypes.ADD_ITEMS) = outbox.enqueue(VENUE, type, JsonObject())
        suspend fun filas(): List<SyncIntentEntity> = dao.allForVenue(VENUE)
        suspend fun numeros() = filas().map { it.seq }
        suspend fun estados() = filas().map { it.status }.distinct()
    }

    /** El «Fence monotónico» del SERVIDOR: rechaza lo igual o menor a lo último que vio de ese serial, venga de la instalación que venga. */
    private fun servidorQueYaVio(ultimo: Long) {
        visto = ultimo
        coEvery { api.syncIntents(VENUE, any()) } answers {
            envios++
            Response.success(
                SyncIntentsResponse(
                    data = secondArg<SyncIntentsRequest>().intents.map { intent ->
                        val seq = intent.seq ?: 0L
                        if (seq <= visto) {
                            SyncIntentAck(intent.id, "REJECTED", "STALE_DEVICE_SEQUENCE", details = JsonObject().apply { addProperty("latestSeq", visto) })
                        } else {
                            SyncIntentAck(intent.id, "ACKED").also { visto = seq }
                        }
                    },
                ),
            )
        }
    }

    @Test
    fun `N86 24-dic - reinstalada y con mas movimientos sin red que los que mando en su vida, entra todo a la primera`() = runTest {
        servidorQueYaVio(11)
        val nueva = Instalacion()
        repeat(33) { nueva.encola(if (it % 11 == 10) SyncIntentTypes.PAY_CASH else SyncIntentTypes.ADD_ITEMS) }

        nueva.outbox.replayNow(VENUE)

        assertThat(nueva.estados()).containsExactly(SyncIntentEntity.STATUS_ACKED)
        assertThat(envios).isEqualTo(1)
    }

    @Test
    fun `reinstalada dos veces y con mas de un envio en espera, nada se rechaza`() = runTest {
        servidorQueYaVio(0)
        repeat(3) { vuelta ->
            hora = HOY + vuelta * UN_MINUTO
            val instalacion = Instalacion()
            repeat(51) { instalacion.encola() }

            instalacion.outbox.replayNow(VENUE)

            assertThat(instalacion.estados()).containsExactly(SyncIntentEntity.STATUS_ACKED)
        }
    }

    @Test
    fun `lo que esperaba con numero chico al actualizar la app conserva su numero y sale antes que lo nuevo`() = runTest {
        // El SERVIDOR retoma una reserva sólo con su número original (Codex r1 de D6): actualizar no toca lo que ya estaba.
        servidorQueYaVio(6)
        val app = Instalacion()
        app.dao.insert(SyncIntentEntity(id = "de-antes", venueId = VENUE, seq = 7, type = SyncIntentTypes.ADD_ITEMS, payloadJson = "{}"))
        val nueva = app.encola()

        app.outbox.replayNow(VENUE)

        assertThat(app.filas().map { it.id }).containsExactly("de-antes", nueva).inOrder()
        assertThat(app.numeros().first()).isEqualTo(7L)
        assertThat(app.estados()).containsExactly(SyncIntentEntity.STATUS_ACKED)
    }

    @Test
    fun `en el mismo segundo, o con el reloj atrasado a medio dia, el numero siempre sube de uno en uno`() = runTest {
        val app = Instalacion()
        app.encola()
        app.encola()
        hora -= 60 * UN_MINUTO
        app.encola()

        val primero = app.numeros().first()
        assertThat(app.numeros()).containsExactly(primero, primero + 1, primero + 2).inOrder()
    }

    @Test
    fun `con el reloj imposible cuenta como antes, y el numero siempre cabe en el SERVIDOR`() = runTest {
        // 1970 (pila agotada) y 2100: `seq` es Int en Postgres; uno que no cabe dejaría la cola reintentando para siempre.
        for (imposible in listOf(0L, ANIO_2100)) {
            hora = imposible
            val app = Instalacion()
            app.encola()
            app.encola()
            assertThat(app.numeros()).containsExactly(1L, 2L).inOrder()
        }
    }

    private companion object {
        const val VENUE = "venue-1"
        const val HOY = 1_798_700_000_000L // 31-dic-2026
        const val UN_MINUTO = 60_000L
        const val ANIO_2100 = 4_102_444_800_000L
    }
}
