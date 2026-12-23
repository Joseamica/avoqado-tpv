package com.jaac.avoqado_tpv.features.tables.data.sync

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.google.common.truth.Truth.assertThat
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/**
 * D2 (hz:2a215c44:D2): la fila de un descuento de producto o categoría dado sin red. Si al reenviarla la cuenta ya lo trae,
 * el SERVIDOR contesta «ya está»; si no, la rechaza (por ámbito, o antes por otra razón, como un permiso quitado) y queda en
 * «Acciones rechazadas» (Codex r9 #1: es el rastro que no se pierde si la CAJERA salió de la cuenta sin leer el aviso). Lo que
 * vale es la cuenta actualizada (Codex r12 #5).
 */
class SyncOutboxDescuentoSinRedTest {

    private val dao = mockk<SyncIntentDao>()
    private val api = mockk<TablesApiService>()
    private val secureStorage = mockk<SecureStorage>()
    private lateinit var outbox: SyncOutbox

    @Before
    fun setUp() {
        clearMocks(dao, api, secureStorage)
        every { secureStorage.getSerialNumber() } returns "term-1"
        every { secureStorage.getFirmaDeAutor() } returns null
        coEvery { dao.resolve(any(), any(), any(), any(), any()) } returns 1
        outbox = SyncOutbox(dao, api, secureStorage, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture())
    }

    private fun responde(
        id: String,
        status: String,
        message: String = "Solo descuentos de orden aplican a la cuenta completa",
        errorCode: String? = "BUSINESS_RULE",
    ) {
        coEvery { api.syncIntents("venue-1", any()) } returns Response.success(
            SyncIntentsResponse(data = listOf(SyncIntentAck(id = id, status = status, errorCode = errorCode, message = message))),
        )
    }

    private fun fila(id: String, payload: String) =
        SyncIntentEntity(id = id, venueId = "venue-1", seq = 1, type = SyncIntentTypes.APPLY_DISCOUNT, payloadJson = payload)

    @Test
    fun d2_el_rechazo_por_ambito_de_un_descuento_dado_sin_red_queda_en_acciones_rechazadas() = runTest {
        val f = fila("id-1", """{"orderId":"o-1","discountId":"d2"}""")
        coEvery { dao.pendingBatchForVenue("venue-1", 50) } returnsMany listOf(listOf(f), emptyList())
        responde("id-1", SyncIntentEntity.STATUS_REJECTED)

        outbox.replayNow("venue-1")

        coVerify { dao.resolve("id-1", SyncIntentEntity.STATUS_REJECTED, any(), any(), any()) }
        coVerify(exactly = 0) { dao.resolve("id-1", SyncIntentEntity.STATUS_DISMISSED, any(), any(), any()) }
    }

    @Test
    fun la_cola_es_una_sola_en_toda_la_app() {
        // Codex r3 #1: con dos instancias cada una tendría su candado y dos envíos se encimarían.
        assertThat(SyncOutbox::class.java.isAnnotationPresent(javax.inject.Singleton::class.java)).isTrue()
    }

    @Test
    fun d2_el_ya_esta_de_un_descuento_dado_sin_red_que_ya_estaba_en_la_cuenta_queda_aceptado() = runTest {
        val f = fila("id-1", """{"orderId":"o-1","discountId":"d2"}""")
        coEvery { dao.pendingBatchForVenue("venue-1", 50) } returnsMany listOf(listOf(f), emptyList())
        responde("id-1", SyncIntentEntity.STATUS_ACKED)

        outbox.replayNow("venue-1")

        coVerify { dao.resolve("id-1", SyncIntentEntity.STATUS_ACKED, any(), any(), any()) }
    }
}
