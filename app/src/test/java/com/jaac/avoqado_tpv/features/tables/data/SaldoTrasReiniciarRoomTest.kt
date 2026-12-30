package com.jaac.avoqado_tpv.features.tables.data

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
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/**
 * hz:d5513640:D9 (N86, 23-dic): una mesa abierta sin internet se cobra en efectivo aunque la app se cierre o la terminal se reinicie antes de
 * que vuelva la red. La cola es la REAL en Room; «reiniciar» es armar todo de nuevo sobre la misma base: lo que sólo vivía en memoria se perdió.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SaldoTrasReiniciarRoomTest {

    private val secureStorage = mockk<SecureStorage>().also { every { it.getSerialNumber() } returns "AVQD-PRUEBA"; every { it.getFirmaDeAutor() } returns null }
    private val api = mockk<TablesApiService>()
    private val db: AvoqadoDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    /** Lo que vive mientras la app está abierta. */
    private inner class App {
        val outbox = SyncOutbox(db.syncIntentDao(), api, secureStorage, shiftRepository = legacyShiftBoundaryFixture())
        val saldo = SaldoDeMesaSinRed(outbox)
        val sesion = TableSession()
        val carrito = PendingRoundCart()
        val repositorio = TablesRepository(api, outbox, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        val envio = EnvioDeRondas(carrito, sesion, repositorio, outbox)

        suspend fun abreLaMesa() {
            sesion.open(tableId = "mesa-1", localOrderId = CUENTA)
            outbox.enqueue(VENUE, SyncIntentTypes.OPEN_TABLE, json("tableId" to "mesa-1", "localOrderId" to CUENTA))
        }

        suspend fun mandaRonda(vararg precios: String) = kotlinx.coroutines.coroutineScope {
            val activa = checkNotNull(sesion.current())
            carrito.ensureOrder(activa)
            precios.forEachIndexed { i, precio -> carrito.addSimple("prod-$i", "Producto $i", BigDecimal(precio)) }
            val termino = async(start = CoroutineStart.UNDISPATCHED) { envio.terminos.first() }
            assertThat(envio.enviar(VENUE, activa)).isTrue()
            assertThat(termino.await().desenlace).isEqualTo(EnvioDeRondas.Desenlace.Encolada)
        }
    }

    @Before
    fun abrir() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun cerrar() {
        soltarMain()
        db.close()
    }

    @Test
    fun D9_la_mesa_abierta_sin_red_se_cobra_por_lo_que_falta_despues_de_reiniciar() = runBlocking<Unit> {
        App().run {
            abreLaMesa()
            mandaRonda("45.50", "20.00")
            mandaRonda("34.50")
            outbox.enqueue(VENUE, SyncIntentTypes.PAY_CASH, json("localOrderId" to CUENTA).apply { addProperty("amountCents", 4000) })
        }

        val reiniciada = App()

        val saldo = reiniciada.saldo.saldo(VENUE, CUENTA)
        assertThat(saldo).isInstanceOf(SaldoSinRed.Conocido::class.java)
        assertThat((saldo as SaldoSinRed.Conocido).rondas).isEqualTo(BigDecimal("100.00"))
        assertThat(saldo.porPagar).isEqualTo(BigDecimal("60.00"))
        val enElPlano = reiniciada.saldo.cuentasSinSubir(VENUE, horaMs = 0L).single().cuenta
        assertThat(enElPlano.importeDesconocido).isFalse()
        assertThat(enElPlano.porCobrarDisplay).isEqualTo("$60.00")
    }

    /** hz:14c40593:D5: la cuenta original ya existe en el SERVIDOR; su ronda se guarda por otro camino ([TablesRepository.addItems]). */
    @Test
    fun D5_lo_que_se_pide_despues_de_separar_sin_red_se_cobra_completo_tras_reiniciar() = runBlocking<Unit> {
        coEvery { api.syncIntents(VENUE, any()) } throws IOException("sin red")
        val nueva = App().run {
            val renglones = listOf(RenglonDeCuenta("tacos", "Tacos", 1, parteCents = 11_880), RenglonDeCuenta("pozole", "Pozole", 1, parteCents = 8_910))
            val cuenta = CuentaParaSeparar(renglones, sinAjustes = true, cobrable = true, version = 7)
            val nueva = repositorio.separarCuenta(VENUE, ORIGINAL, "mesa-1", "Mesa 4", cuenta, setOf("pozole")).getOrThrow().orderId
            sesion.start(TableSession.Active(tableId = "mesa-1", orderId = ORIGINAL, version = 7))
            mandaRonda("45.50", "20.00")
            sesion.open(tableId = "mesa-1", localOrderId = nueva)
            mandaRonda("30.00")
            nueva
        }

        val reiniciada = App()

        assertThat((reiniciada.saldo.saldo(VENUE, ORIGINAL) as? SaldoSinRed.Conocido)?.porPagar).isEqualTo(BigDecimal("184.30")) // 118.80 + 65.50
        assertThat((reiniciada.saldo.saldo(VENUE, nueva) as? SaldoSinRed.Conocido)?.porPagar).isEqualTo(BigDecimal("119.10")) // 89.10 + 30
        assertThat(reiniciada.saldo.cuentasSinSubir(VENUE, horaMs = 0L).associate { it.cuenta.id to it.cuenta.porCobrarDisplay })
            .containsExactly(ORIGINAL, "$184.30", nueva, "$119.10")
    }

    @Test
    fun D9_el_valor_de_la_ronda_se_queda_en_la_terminal() = runBlocking<Unit> {
        val enviados = mutableListOf<SyncIntentsRequest>()
        coEvery { api.syncIntents(VENUE, any()) } answers {
            enviados += secondArg<SyncIntentsRequest>()
            Response.success(SyncIntentsResponse(data = secondArg<SyncIntentsRequest>().intents.map { SyncIntentAck(it.id, "ACKED") }))
        }
        App().run {
            abreLaMesa()
            mandaRonda("45.50")
        }

        App().outbox.replayNow(VENUE)

        assertThat(enviados.flatMap { it.intents }.last().payload.keySet()).containsExactly("localOrderId", "items")
    }

    private fun json(vararg campos: Pair<String, String>) = JsonObject().apply { campos.forEach { (clave, valor) -> addProperty(clave, valor) } }

    private companion object {
        const val VENUE = "v"
        const val CUENTA = "local-1"
        const val ORIGINAL = "cuenta-original"
    }
}
