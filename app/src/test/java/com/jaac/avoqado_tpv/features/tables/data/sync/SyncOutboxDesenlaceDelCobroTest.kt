package com.jaac.avoqado_tpv.features.tables.data.sync

import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import kotlinx.coroutines.CoroutineStart
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import android.app.Application
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException

/**
 * D19 (`na78d478`, 18-nov, PAX del Alien): el efectivo de Mesas decía «Cobro guardado · Cobrado $203» con el cobro RECHAZADO
 * por el SERVIDOR. Otro reproductor de la cola (el plano o el trabajador) mandó el PAY_CASH mientras «Cobrar» esperaba el
 * candado; cuando «Cobrar» lo tuvo, su lote ya no traía ese cobro y, sin acuse propio, contestaba «guardado».
 *
 * [SyncOutbox.reproducirYResolver] decide, BAJO el mismo candado, qué contestó el SERVIDOR de ESE intent: el acuse de la
 * pasada propia (de la respuesta completa, se haya podido guardar o no) o, si no lo hubo, su fila en la cola. Room real bajo
 * Robolectric; las fallas de la base se inyectan con un `spyk` del DAO.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SyncOutboxDesenlaceDelCobroTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val secureStorage = mockk<SecureStorage>().also { every { it.getSerialNumber() } returns "AVQD-2841548417"; every { it.getFirmaDeAutor() } returns null }
    private val api = mockk<TablesApiService>()
    private val enviados = mutableListOf<SyncIntentsRequest>()
    private val db: AvoqadoDatabase = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val dao: SyncIntentDao = spyk(db.syncIntentDao())
    private val outbox = SyncOutbox(dao, api, secureStorage, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture(), reloj = SIN_HORA)

    @After
    fun cerrar() = db.close()

    /** El servidor contesta cada envío con [responde]; una excepción simula la red caída o la respuesta perdida. */
    private fun servidor(responde: (SyncIntentsRequest) -> List<SyncIntentAck>) {
        coEvery { api.syncIntents(VENUE, any()) } answers {
            val request = secondArg<SyncIntentsRequest>()
            enviados += request
            Response.success(SyncIntentsResponse(data = responde(request)))
        }
    }

    private fun acepta(id: String) = SyncIntentAck(id, "ACKED", result = JsonObject().apply {
        addProperty("paymentId", "pago-$id")
        addProperty("orderNumber", "ORD-7770")
    })

    private fun rechaza(id: String, message: String? = "Order not found") =
        SyncIntentAck(id, "REJECTED", errorCode = "BUSINESS_RULE", message = message)

    private fun stale(id: String, latestSeq: Long) = SyncIntentAck(
        id = id,
        status = "REJECTED",
        errorCode = "STALE_DEVICE_SEQUENCE",
        message = "La secuencia del dispositivo ya fue utilizada. Requiere revisión antes de repetir la operación.",
        details = JsonObject().apply { addProperty("latestSeq", latestSeq) },
    )

    private suspend fun encola(type: String = SyncIntentTypes.PAY_CASH): String = outbox.enqueue(VENUE, type, JsonObject())
    private suspend fun fila(id: String): SyncIntentEntity = db.syncIntentDao().allForVenue(VENUE).first { it.id == id }

    /** hz:403fe421:D6: el camino directo rechazó la ronda mientras la cola la estaba mandando; manda lo que contestó la cola. */
    @Test
    fun `rechazar espera a la pasada en curso y no pisa una ronda que si entro`() = kotlinx.coroutines.runBlocking<Unit> {
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val enviando = CompletableDeferred<Unit>()
        val contesta = CompletableDeferred<Unit>()
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            enviando.complete(Unit)
            contesta.await()
            Response.success(SyncIntentsResponse(data = listOf(acepta(ronda))))
        }
        val cola = launch { outbox.replayNow(VENUE) }
        enviando.await()
        val rechazo = async { outbox.rechazar(VENUE, ronda, "PAID", "La cuenta ya se cobró") }
        contesta.complete(Unit)

        assertThat(rechazo.await()).isEqualTo(SyncIntentEntity.STATUS_ACKED)
        cola.join()

        val otra = encola(SyncIntentTypes.ADD_ITEMS)
        assertThat(outbox.rechazar(VENUE, otra, "AGOTADO", "Café está agotado")).isEqualTo(SyncIntentEntity.STATUS_REJECTED)
        assertThat(fila(otra).message).isEqualTo("Café está agotado")
    }

    /** hz:403fe421:D6 (Codex r6 #8): con el reloj de la prueba, los 10 s pasan al instante. */
    @Test
    fun `rechazar no deja al mesero esperando a que la cola suba lo de otras mesas`() = runTest {
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val enviando = CompletableDeferred<Unit>()
        val contesta = CompletableDeferred<Unit>()
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            enviando.complete(Unit)
            contesta.await()
            Response.success(SyncIntentsResponse(data = listOf(rechaza(ronda))))
        }
        val cola = launch { outbox.replayNow(VENUE) }
        enviando.await()

        assertThat(outbox.rechazar(VENUE, ronda, "PAID", "La cuenta ya se cobró")).isEqualTo(SyncIntentEntity.STATUS_PENDING)
        contesta.complete(Unit)
        cola.join()
        assertThat(fila(ronda).status).isEqualTo(SyncIntentEntity.STATUS_REJECTED) // la cola dejó el rechazo a la vista
    }

    /** hz:403fe421:D6 (Codex r7 #8): el choque de versión tampoco espera a que suba lo de otras mesas, y al vencer manda la fila. */
    @Test
    fun `resolver una ronda no espera de mas y al vencer dice lo que ya quedo guardado`() = runTest {
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val enviando = CompletableDeferred<Unit>()
        val contesta = CompletableDeferred<Unit>()
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            enviando.complete(Unit)
            contesta.await()
            Response.success(SyncIntentsResponse(data = emptyList()))
        }
        val cola = launch { outbox.replayNow(VENUE) }
        enviando.await()

        assertThat(outbox.resolverSinEsperarDeMas(VENUE, ronda)).isEqualTo(SyncOutbox.DesenlaceDelIntent.EnEspera)
        outbox.applyAck(ronda, SyncIntentEntity.STATUS_ACKED, null)
        assertThat(outbox.resolverSinEsperarDeMas(VENUE, ronda)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.Aceptado::class.java)
        assertThat(outbox.rechazar(VENUE, ronda, "PAID", "La cuenta ya se cobró")).isEqualTo(SyncIntentEntity.STATUS_ACKED)
        contesta.complete(Unit)
        cola.join()
    }

    /** hz:403fe421:D6: «Enviar ronda» rechazada se reconoce por su mesa y productos, y ese texto no viaja al SERVIDOR. */
    @Test
    fun `la descripcion de una ronda se queda en la terminal y sale con su rechazo`() = runTest {
        servidor { request -> request.intents.map { rechaza(it.id) } }
        outbox.enqueue(VENUE, SyncIntentTypes.ADD_ITEMS, JsonObject().apply {
            addProperty("orderId", "orden-1")
            addProperty(SyncOutbox.DESCRIPCION_LOCAL, "Mesa 5 · 2 × Café")
        })
        encola(SyncIntentTypes.CLEAR_TABLE)
        outbox.replayNow(VENUE)

        assertThat(enviados.flatMap { it.intents }.first().payload.keySet()).containsExactly("orderId")
        assertThat(outbox.rejectedIntents(VENUE).map { it.descripcion }).containsExactly("Mesa 5 · 2 × Café", null)
    }

    /** hz:2eb4740a:D13: la terminal se actualizó con una ronda de la versión anterior todavía sin subir. */
    @Test
    fun `D13 una ronda guardada por la version anterior sube igual`() = runTest {
        val items = """[{"productId":"cafe","quantity":2,"externalId":"sync:r1:0","displayedUnitPrice":5000,"catalogAt":"2026-12-24T18:00:00.000Z"}]"""
        servidor { request -> request.intents.map { acepta(it.id) } }
        outbox.enqueue(VENUE, SyncIntentTypes.ADD_ITEMS, JsonParser.parseString("""{"orderId":"orden-1","items":$items,"valorLocal":100.00}""").asJsonObject)
        outbox.replayNow(VENUE)

        assertThat(enviados.single().intents.single().payload.toString()).isEqualTo("""{"orderId":"orden-1","items":$items}""")
    }

    /** N86, 23-dic: «Cortesía de cuenta» rechazada no decía de qué mesa, ni un cobro en efectivo de cuánto. */
    @Test
    fun `D4 todo lo rechazado dice de que mesa era y el efectivo cuanto`() = runTest {
        val sesion = TableSession().apply {
            start(TableSession.Active(tableId = "m8", tableNumber = "M8", areaName = "Terraza", orderId = "orden-1", localOrderId = "local-1"))
        }
        val conSesion = SyncOutbox(
            dao, api, secureStorage, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture(), tableSession = sesion,
        )
        servidor { request -> request.intents.map { rechaza(it.id) } }
        conSesion.enqueue(VENUE, SyncIntentTypes.COMP_ORDER, JsonObject().apply { addProperty("orderId", "orden-1") })
        conSesion.enqueue(VENUE, SyncIntentTypes.PAY_CASH, JsonObject().apply {
            addProperty("localOrderId", "local-1")
            addProperty("amountCents", 10710)
            addProperty("tipCents", 1000)
        })
        conSesion.enqueue(VENUE, SyncIntentTypes.CLEAR_TABLE, JsonObject().apply { addProperty("orderId", "otra") })
        conSesion.replayNow(VENUE)

        assertThat(enviados.flatMap { it.intents }.none { it.payload.has(SyncOutbox.DESCRIPCION_LOCAL) }).isTrue()
        assertThat(conSesion.rejectedIntents(VENUE).map { it.descripcion })
            .containsExactly("Mesa M8 · Terraza", "Mesa M8 · Terraza · $107.10 · propina $10.00", null)
    }

    // region — otro reproductor ya mandó el cobro y GUARDÓ la respuesta (el caso que se reprodujo en la PAX)

    @Test
    fun `P1 otro reproductor guardo el rechazo antes de que Cobrar tomara el candado - rechazado, nunca guardado`() = runTest {
        servidor { request -> request.intents.map { rechaza(it.id) } }
        val cobro = encola()
        outbox.replayNow(VENUE) // el plano o el trabajador, antes que «Cobrar»

        val desenlace = outbox.reproducirYResolver(VENUE, cobro)

        assertThat(desenlace).isEqualTo(SyncOutbox.DesenlaceDelIntent.Rechazado("BUSINESS_RULE", "Order not found"))
    }

    @Test
    fun `otro reproductor guardo la aceptacion - registrado con lo que contesto el servidor`() = runTest {
        servidor { request -> request.intents.map { acepta(it.id) } }
        val cobro = encola()
        outbox.replayNow(VENUE)

        val desenlace = outbox.reproducirYResolver(VENUE, cobro)

        assertThat(desenlace).isInstanceOf(SyncOutbox.DesenlaceDelIntent.Aceptado::class.java)
        val result = (desenlace as SyncOutbox.DesenlaceDelIntent.Aceptado).result
        assertThat(result?.get("paymentId")?.asString).isEqualTo("pago-$cobro")
        assertThat(result?.get("orderNumber")?.asString).isEqualTo("ORD-7770")
    }

    @Test
    fun `un rechazo que el gerente ya marco resuelto sigue siendo rechazo`() = runTest {
        servidor { request -> request.intents.map { rechaza(it.id) } }
        val cobro = encola()
        outbox.replayNow(VENUE)
        outbox.dismissRejected(VENUE, cobro)

        assertThat(outbox.reproducirYResolver(VENUE, cobro))
            .isEqualTo(SyncOutbox.DesenlaceDelIntent.Rechazado("BUSINESS_RULE", "Order not found"))
    }

    // endregion

    // region — la pasada propia

    @Test
    fun `sin red el cobro sigue en espera`() = runTest {
        coEvery { api.syncIntents(VENUE, any()) } throws IOException("sin red")
        val cobro = encola()

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isEqualTo(SyncOutbox.DesenlaceDelIntent.EnEspera)
        assertThat(fila(cobro).status).isEqualTo(SyncIntentEntity.STATUS_PENDING)
    }

    @Test
    fun `un RETRY nunca es la ultima palabra - sigue en espera`() = runTest {
        servidor { request -> request.intents.map { SyncIntentAck(it.id, "RETRY", errorCode = "VERSION_CONFLICT") } }
        val cobro = encola()

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isEqualTo(SyncOutbox.DesenlaceDelIntent.EnEspera)
    }

    @Test
    fun `P1 el rechazo propio que la base no deja guardar sigue siendo rechazo`() = runTest {
        servidor { request -> request.intents.map { rechaza(it.id) } }
        val cobro = encola()
        coEvery { dao.resolve(cobro, any(), any(), any(), any()) } throws SQLiteFullException("disco lleno")

        assertThat(outbox.reproducirYResolver(VENUE, cobro))
            .isEqualTo(SyncOutbox.DesenlaceDelIntent.Rechazado("BUSINESS_RULE", "Order not found"))
        assertThat(fila(cobro).status).isEqualTo(SyncIntentEntity.STATUS_PENDING) // se reenvía después; el servidor deduplica
    }

    @Test
    fun `la aceptacion propia que la base no deja guardar sigue siendo aceptacion`() = runTest {
        servidor { request -> request.intents.map { acepta(it.id) } }
        val cobro = encola()
        coEvery { dao.resolve(cobro, any(), any(), any(), any()) } throws SQLiteFullException("disco lleno")

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.Aceptado::class.java)
    }

    @Test
    fun `P1 el acuse del cobro detras de una fila que la base no deja guardar se toma de la respuesta completa`() = runTest {
        servidor { request -> request.intents.map { if (it.type == SyncIntentTypes.PAY_CASH) rechaza(it.id) else acepta(it.id) } }
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val cobro = encola()
        coEvery { dao.resolve(ronda, any(), any(), any(), any()) } throws SQLiteFullException("disco lleno")

        assertThat(outbox.reproducirYResolver(VENUE, cobro))
            .isEqualTo(SyncOutbox.DesenlaceDelIntent.Rechazado("BUSINESS_RULE", "Order not found"))
    }

    @Test
    fun `si la base no dejo guardar un acuse de la pasada y el cobro quedo en espera - no se sabe`() = runTest {
        // El servidor contestó la ronda y cortó en RETRY antes del cobro; la ronda no se pudo guardar: la cola ya no es de fiar.
        servidor { request ->
            request.intents.map { if (it.type == SyncIntentTypes.PAY_CASH) SyncIntentAck(it.id, "RETRY") else acepta(it.id) }
        }
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val cobro = encola()
        coEvery { dao.resolve(ronda, any(), any(), any(), any()) } throws SQLiteFullException("disco lleno")

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.NoSeSabe::class.java)
    }

    @Test
    fun `una fila anterior ya descartada por su ruta en linea NO es una falla - el cobro sigue en espera`() = runTest {
        // Codex r3 #4: el `0` filas de `resolve` es normal (la ronda ya salió por su ruta en línea y se descartó).
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val cobro = encola()
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            val request = secondArg<SyncIntentsRequest>()
            db.syncIntentDao().discardPending(ronda) // mientras el lote viajaba
            Response.success(SyncIntentsResponse(data = request.intents.map {
                if (it.type == SyncIntentTypes.PAY_CASH) SyncIntentAck(it.id, "RETRY") else acepta(it.id)
            }))
        }

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isEqualTo(SyncOutbox.DesenlaceDelIntent.EnEspera)
    }

    @Test
    fun `si no se puede leer el lote de la cola no sale una excepcion - no se sabe`() = runTest {
        val cobro = encola()
        coEvery { dao.pendingBatchForVenue(VENUE, any()) } throws SQLiteFullException("base dañada")

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.NoSeSabe::class.java)
    }

    @Test
    fun `si no se puede leer la fila del cobro - no se sabe`() = runTest {
        coEvery { api.syncIntents(VENUE, any()) } throws IOException("sin red")
        val cobro = encola()
        coEvery { dao.leer(VENUE, cobro) } throws SQLiteFullException("base dañada")

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.NoSeSabe::class.java)
    }

    @Test
    fun `un cobro de otra sucursal no se confunde - no se sabe`() = runTest {
        coEvery { api.syncIntents(any(), any()) } throws IOException("sin red")
        val cobro = encola()

        assertThat(outbox.reproducirYResolver("otra-sucursal", cobro)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.NoSeSabe::class.java)
    }

    // endregion

    // region — D6: un rechazo por número sólo cuenta cuando queda como rechazo

    @Test
    fun `D6 renumera y el reenvio se acepta - registrado, no el rechazo por numero`() = runTest {
        var visto = 40L
        servidor { request ->
            request.intents.map { if ((it.seq ?: 0L) <= visto) stale(it.id, visto) else acepta(it.id).also { _ -> visto = it.seq!! } }
        }
        val cobro = encola()

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.Aceptado::class.java)
    }

    @Test
    fun `D6 renumera y el reenvio pierde la respuesta - sigue en espera, no el rechazo por numero`() = runTest {
        var llamadas = 0
        coEvery { api.syncIntents(VENUE, any()) } answers {
            val request = secondArg<SyncIntentsRequest>()
            llamadas++
            if (llamadas == 1) Response.success(SyncIntentsResponse(data = request.intents.map { stale(it.id, 40) }))
            else throw IOException("respuesta perdida")
        }
        val cobro = encola()

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isEqualTo(SyncOutbox.DesenlaceDelIntent.EnEspera)
        assertThat(fila(cobro).seq).isEqualTo(41L)
    }

    @Test
    fun `D6 renumera y el reenvio queda en RETRY - sigue en espera`() = runTest {
        var llamadas = 0
        servidor { request ->
            llamadas++
            if (llamadas == 1) request.intents.map { stale(it.id, 40) } else request.intents.map { SyncIntentAck(it.id, "RETRY") }
        }
        val cobro = encola()

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isEqualTo(SyncOutbox.DesenlaceDelIntent.EnEspera)
    }

    @Test
    fun `D6 el rechazo por numero que se guarda como rechazo si cuenta`() = runTest {
        // El reenvío vuelve a chocar (otra instalación sigue adelante): D6 ya no renumera otra vez y lo guarda como rechazo.
        servidor { request -> request.intents.map { stale(it.id, 1000) } }
        val cobro = encola()

        val desenlace = outbox.reproducirYResolver(VENUE, cobro)

        assertThat(desenlace).isInstanceOf(SyncOutbox.DesenlaceDelIntent.Rechazado::class.java)
        assertThat((desenlace as SyncOutbox.DesenlaceDelIntent.Rechazado).errorCode).isEqualTo("STALE_DEVICE_SEQUENCE")
        assertThat(fila(cobro).status).isEqualTo(SyncIntentEntity.STATUS_REJECTED)
    }

    // endregion

    // region — la cancelación sale como siempre (Task6 F3)

    @Test
    fun `una cancelacion a media respuesta sale como antes y no sigue avisando`() = runTest {
        // Codex r3 #1 pedía guardar el resto de la respuesta al cancelar; r5 y r6 mostraron que eso rompía otros flujos (la
        // versión de la mesa, la recuperación de D6). Queda declarado: si el trabajador se cancela entre dos acuses y «Cobrar»
        // decide ya sin red, ve el cobro en espera; al volver la red, el reenvío trae el mismo rechazo.
        servidor { request -> request.intents.map { if (it.type == SyncIntentTypes.PAY_CASH) rechaza(it.id) else acepta(it.id) } }
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        encola()

        lateinit var trabajador: Job
        val avisados = mutableListOf<String>()
        var siguio = false
        trabajador = launch {
            outbox.replayNow(VENUE) { intent, _ ->
                // Como el aviso de producción (`TableSyncCoordinator.handleAck` entra con `withContext`), revisa la
                // cancelación al entrar. D674: sin esto la prueba dependía de una carrera de hilos. Room 2.7 corre cada
                // consulta bajo su propio trabajo, así que la cancelación sólo sale de `dao.resolve` si la consulta hizo
                // pausa; si el hilo de Room terminaba antes, la pasada seguía hasta el final y `siguio` quedaba en true
                // (CI del PR #120 de la TPV, corrida 44952419420).
                currentCoroutineContext().ensureActive()
                avisados += intent.id
                if (intent.id == ronda) trabajador.cancel() // WorkManager lo detiene
            }
            siguio = true
        }
        trabajador.join()

        // Como en `main`: la cancelación sale y lo que seguía después de `replayNow` no corre. Sale en `dao.resolve` del cobro
        // si Room hizo pausa, o en su aviso si no: en los dos casos el cobro ya no se avisa.
        assertThat(avisados).containsExactly(ronda)
        assertThat(siguio).isFalse()
        assertThat(trabajador.isCancelled).isTrue()
    }

    // endregion

    // region — el replay de siempre no cambia

    @Test
    fun `resolver el cobro drena toda la cola en orden`() = runTest {
        servidor { request -> request.intents.map { acepta(it.id) } }
        val abrir = encola(SyncIntentTypes.OPEN_TABLE)
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val cobro = encola()

        outbox.reproducirYResolver(VENUE, cobro)

        assertThat(enviados.single().intents.map { it.id }).containsExactly(abrir, ronda, cobro).inOrder()
        assertThat(listOf(abrir, ronda, cobro).map { fila(it).status }.distinct()).containsExactly(SyncIntentEntity.STATUS_ACKED)
    }

    // endregion

    // region — Codex r4

    @Test
    fun `P1 D6 un rechazo por numero que la base no deja guardar NO se anuncia como rechazo - no se sabe`() = runTest {
        // r4 #4: la fila sigue en espera; la siguiente pasada puede renumerarla y registrarla.
        servidor { request -> request.intents.map { stale(it.id, 1000) } }
        val cobro = encola()
        coEvery { dao.resolve(cobro, any(), any(), any(), any()) } throws SQLiteFullException("disco lleno")

        assertThat(outbox.reproducirYResolver(VENUE, cobro)).isInstanceOf(SyncOutbox.DesenlaceDelIntent.NoSeSabe::class.java)
        assertThat(fila(cobro).status).isEqualTo(SyncIntentEntity.STATUS_PENDING)
    }

    @Test
    fun `cada acuse se avisa antes de guardar el siguiente, como siempre`() = runTest {
        // Codex r5 #1: avisar todos al final dejaba que un aviso viejo (la versión 11 de una mesa) pisara la que la pantalla
        // acababa de leer (12), y la siguiente ronda rebotaba con 409.
        servidor { request -> request.intents.map { acepta(it.id) } }
        val ronda = encola(SyncIntentTypes.ADD_ITEMS)
        val cobro = encola()
        val estadoDelCobroAlAvisarLaRonda = mutableListOf<String>()

        outbox.replayNow(VENUE) { intent, _ -> if (intent.id == ronda) estadoDelCobroAlAvisarLaRonda += fila(cobro).status }

        assertThat(estadoDelCobroAlAvisarLaRonda).containsExactly(SyncIntentEntity.STATUS_PENDING)
        assertThat(fila(cobro).status).isEqualTo(SyncIntentEntity.STATUS_ACKED)
    }

    // endregion

    @Test
    fun `D6 la mesa se cierra justo al descartar una ronda rechazada - queda en acciones rechazadas`() = runTest {
        // hz:403fe421:D6 (Codex r3 #1): el descarte termina aunque la pantalla ya no exista, y nadie veía el rechazo.
        val repo = TablesRepository(api, outbox, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        coEvery { api.addItems(any(), any(), any()) } returns
            Response.error(400, """{"message":"Se vende por peso"}""".toResponseBody("application/json".toMediaTypeOrNull()))
        lateinit var envio: Job
        coEvery { dao.discardPending(any()) } coAnswers { envio.cancel(); callOriginal() }

        envio = launch(start = CoroutineStart.LAZY) { repo.addItems(VENUE, "orden-1", listOf(AddOrderItemRequest(productId = "p", quantity = 1)), 1) }
        envio.join()

        assertThat(outbox.rejectedIntents(VENUE).map { it.type }).containsExactly(SyncIntentTypes.ADD_ITEMS)
    }

    private companion object {
        const val VENUE = "venue-1"
    }
}
