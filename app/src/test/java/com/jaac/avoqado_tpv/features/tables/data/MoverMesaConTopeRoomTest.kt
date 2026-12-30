package com.jaac.avoqado_tpv.features.tables.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * hz:cf2c4372:D6 (Codex r1 #2, r2): con la cola REAL en Room, el tope de 10 s corta la espera del envío sin perder nada: la fila
 * sigue en espera, el candado de la cola queda libre y el siguiente envío manda la MISMA llave y la deja ACKED con su versión.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MoverMesaConTopeRoomTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val secureStorage = mockk<SecureStorage>().also { every { it.getSerialNumber() } returns "AVQD-PRUEBA"; every { it.getFirmaDeAutor() } returns null }
    private val api = mockk<TablesApiService>()
    private val db: AvoqadoDatabase = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val outbox = SyncOutbox(db.syncIntentDao(), api, secureStorage, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture())
    private val repo = TablesRepository(api, outbox, mockk<PermissionsRepository>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    @After
    fun cerrar() = db.close()

    @Test
    // Reloj real a propósito: con runTest, mientras Room trabaja en sus hilos el reloj virtual salta los 10 s y el tope corta
    // antes de que el envío salga (pasaba en la Mac y fallaba en el CI). Cuesta ~10 s de pared.
    fun el_tope_deja_la_fila_en_espera_y_el_siguiente_envio_la_confirma_con_la_misma_llave() = runBlocking {
        val llaves = java.util.Collections.synchronizedList(mutableListOf<String>())
        var colgado = true
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            val id = secondArg<com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest>().intents.single().id
            llaves += id
            if (colgado) delay(60_000)
            Response.success(
                SyncIntentsResponse(
                    data = listOf(SyncIntentAck(id = id, status = "ACKED", result = JsonParser.parseString("""{"version":8}""").asJsonObject)),
                ),
            )
        }

        val movida = repo.moveOrder(VENUE, "O1", isProvisional = false, targetTableId = "mesa-9").getOrThrow()

        assertThat(movida.queued).isTrue()
        assertThat(llaves).hasSize(1) // el tope cortó un envío que sí salió, no uno que nunca llegó a la red
        val pendiente = db.syncIntentDao().pendingBatchForVenue(VENUE, 50).single()

        colgado = false
        outbox.replayNow(VENUE) // si el candado de la cola siguiera tomado por el envío cortado, esto no regresaría

        assertThat(llaves).containsExactly(pendiente.id, pendiente.id)
        val confirmada = db.syncIntentDao().leer(VENUE, pendiente.id)
        assertThat(confirmada?.status).isEqualTo(SyncIntentEntity.STATUS_ACKED)
        assertThat(confirmada?.resultJson).contains("8")
    }

    private companion object {
        const val VENUE = "venue-1"
    }
}
