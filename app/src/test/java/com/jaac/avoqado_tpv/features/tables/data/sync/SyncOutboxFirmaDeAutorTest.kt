package com.jaac.avoqado_tpv.features.tables.data.sync

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.tables.data.CuentaParaSeparar
import com.jaac.avoqado_tpv.features.tables.data.RenglonDeCuenta
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/**
 * hz:14c40593:D7: un MESERO cobra una mesa sin red, entra COCINA y vuelve la red. La cola sube con la sesión de COCINA, pero cada
 * operación lleva la firma de quien la hizo, tomada al escribirla y no al mandarla.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SyncOutboxFirmaDeAutorTest {
    private var firma: String? = "firma-mesero"
    private val secureStorage = mockk<SecureStorage>().also {
        every { it.getSerialNumber() } returns "AVQD-2841548417"
        every { it.getFirmaDeAutor() } answers { firma }
    }
    private val api = mockk<TablesApiService>()
    private val enviados = mutableListOf<SyncIntentsRequest>()
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
        .allowMainThreadQueries().build()
    private val outbox = SyncOutbox(db.syncIntentDao(), api, secureStorage, shiftRepository = legacyShiftBoundaryFixture())

    @After
    fun cerrar() = db.close()

    private fun servidor(hayRed: () -> Boolean) = coEvery { api.syncIntents("venue", any()) } answers {
        if (!hayRed()) throw IOException("sin red")
        val request = secondArg<SyncIntentsRequest>().also { enviados += it }
        Response.success(SyncIntentsResponse(data = request.intents.map { SyncIntentAck(it.id, "ACKED") }))
    }

    private fun cobro() = JsonObject().apply { addProperty("orderId", "orden-1"); addProperty("amountCents", 16900) }

    @Test
    fun `lo que cobro el mesero sin red sube con SU firma aunque ya este adentro cocina`() = runTest {
        var red = false
        servidor { red }
        val payload = cobro()
        outbox.enqueue("venue", SyncIntentTypes.PAY_CASH, payload)
        outbox.replayNow("venue")
        firma = "firma-cocina"
        outbox.enqueue("venue", SyncIntentTypes.CLEAR_TABLE, JsonObject())
        red = true
        outbox.replayNow("venue")

        val intents = enviados.flatMap { it.intents }
        assertThat(intents.map { it.firmaDeAutor }).containsExactly("firma-mesero", "firma-cocina").inOrder()
        assertThat(intents.first().payload.keySet()).containsExactly("orderId", "amountCents")
        assertThat(payload.keySet()).containsExactly("orderId", "amountCents")
        assertThat(Gson().toJson(intents.first())).contains("\"firmaDeAutor\":\"firma-mesero\"")
    }

    /** hz:14c40593:D5: con `runBlocking`: con reloj virtual se saltan los 10 s que espera la separación. */
    @Test
    fun `la cuenta que separo y cobro el mesero sin red sube con su firma, y nada de la terminal viaja`() = runBlocking<Unit> {
        var red = false
        servidor { red }
        val repo = TablesRepository(api, outbox, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        val pozole = RenglonDeCuenta("item-pozole", "Pozole", cantidad = 1, parteCents = 8_910)
        val cuenta = CuentaParaSeparar(
            listOf(RenglonDeCuenta("item-tacos", "Tacos", cantidad = 1, parteCents = 11_880), pozole), sinAjustes = false, cobrable = true,
        )
        val nueva = repo.separarCuenta("venue", "orden-1", "mesa-4", "Mesa 4", cuenta, setOf(pozole.id)).getOrThrow().orderId
        repo.payCash("venue", nueva, isProvisional = true, amount = BigDecimal("89.10")).getOrThrow()
        firma = "firma-cocina"
        red = true
        outbox.replayNow("venue")

        val intents = enviados.flatMap { it.intents }
        assertThat(intents.map { it.type to it.firmaDeAutor })
            .containsExactly(SyncIntentTypes.SPLIT_ORDER to "firma-mesero", SyncIntentTypes.PAY_CASH to "firma-mesero").inOrder()
        assertThat(intents.first().payload.keySet())
            .containsExactly("orderId", "itemRefs", "newLocalOrderId", "importeCents", "sinAjustes", "rechazarSiCobraLaTerminal")
        assertThat(intents.last().payload.get("localOrderId").asString).isEqualTo(nueva)
        assertThat(intents.last().payload.keySet()).doesNotContain(SyncOutbox.FIRMA_LOCAL)
    }

    @Test
    fun `sin firma y con una fila de la app anterior la operacion viaja como siempre`() = runTest {
        servidor { true }
        firma = null
        outbox.enqueue("venue", SyncIntentTypes.PAY_CASH, cobro())
        db.syncIntentDao().insertWithSeq(
            com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity(
                id = "vieja", venueId = "venue", seq = 0, type = SyncIntentTypes.PAY_CASH, payloadJson = Gson().toJson(cobro()),
            ),
        )
        outbox.replayNow("venue")

        val intents = enviados.flatMap { it.intents }
        assertThat(intents).hasSize(2)
        assertThat(intents.map { it.firmaDeAutor }).containsExactly(null, null)
        assertThat(Gson().toJson(intents.first())).doesNotContain("firma")
        assertThat(intents.map { it.payload.keySet() }.toSet()).containsExactly(setOf("orderId", "amountCents"))
    }

    /**
     * hz:9a3fa1e1:D4 (auditoría r10 #1): una cuenta de barra va por la cola aunque haya red, y ahí el SERVIDOR no pone el cargo por grupo: si se abrió
     * sin red pudo cobrarse aquí mismo. Con cuánto lleva guardada al salir sabe si acaba de abrirse, sin depender del reloj del aparato.
     */
    @Test
    fun `D4 la apertura dice cuanto lleva guardada al salir y lo demas viaja como siempre`() = runTest {
        servidor { true }
        fun fila(id: String, tipo: String, haceMs: Long) = com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity(
            id = id, venueId = "venue", seq = 0, type = tipo, payloadJson = "{}", createdAt = System.currentTimeMillis() - haceMs,
        )
        db.syncIntentDao().insertWithSeq(fila("vieja", SyncIntentTypes.OPEN_TABLE, 3_600_000))
        db.syncIntentDao().insertWithSeq(fila("ronda", SyncIntentTypes.ADD_ITEMS, 0))
        outbox.enqueue("venue", SyncIntentTypes.OPEN_TABLE, JsonObject(), id = "nueva")
        outbox.replayNow("venue")

        val intents = enviados.flatMap { it.intents }.associateBy { it.id }
        assertThat(intents.getValue("nueva").edadMs).isIn(com.google.common.collect.Range.closed(0L, 10_000L))
        assertThat(intents.getValue("vieja").edadMs).isAtLeast(3_600_000L)
        assertThat(Gson().toJson(intents.getValue("ronda"))).doesNotContain("edadMs")
    }
}
