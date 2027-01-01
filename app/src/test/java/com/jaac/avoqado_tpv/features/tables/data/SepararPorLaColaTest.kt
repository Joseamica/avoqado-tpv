package com.jaac.avoqado_tpv.features.tables.data

import android.app.Application
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository.CuentaNoSeparadaException
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository.ItemCompRequiresConnectionException
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository.RemoveDiscountRequiresConnectionException
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository.RemoveServiceChargeRequiresConnectionException
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository.ScopedDiscountRequiresConnectionException
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository.SeparacionSinConfirmarException
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository.TableOpenOutcome
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderDetailResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException

/**
 * hz:14c40593:D5 (T1): «Separar cuenta» viaja por la cola con la llave de la cuenta nueva puesta en la terminal, y nada de la cuenta
 * original le gana a su separación. Con la cola REAL en Room; el SERVIDOR es un doble de `sync/intents`, y cualquier llamada directa que
 * no esté preparada truena ([api] es estricto). La mesa es la del plan: Tacos, Refresco y Pozole con 10 % de descuento y 10 % de servicio.
 *
 * `runBlocking` a propósito, no `runTest`: con reloj virtual, mientras Room trabaja en sus hilos se saltan los 10 s del tope.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SepararPorLaColaTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val secureStorage = mockk<SecureStorage>().also { every { it.getSerialNumber() } returns "AVQD-PRUEBA"; every { it.getFirmaDeAutor() } returns null }
    private val api = mockk<TablesApiService>()
    private val enviados = mutableListOf<SyncIntentsRequest>()
    private val db: AvoqadoDatabase = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val dao: SyncIntentDao = spyk(db.syncIntentDao())
    private val outbox = SyncOutbox(dao, api, secureStorage, shiftRepository = legacyShiftBoundaryFixture())
    private val repo = TablesRepository(api, outbox, mockk<PermissionsRepository>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    @After
    fun cerrar() = db.close()

    // ── La separación viaja por la cola ─────────────────────────────────────

    @Test
    fun `P1 la separación ya está guardada en la terminal cuando sale la primera petición`() = runBlocking<Unit> {
        var alSalir: List<SyncIntentEntity> = emptyList()
        servidor { pedido ->
            alSalir = dao.pendingForVenue(VENUE)
            pedido.intents.map { separada(it.id) }
        }

        separar(POZOLE)

        val fila = alSalir.single()
        assertThat(fila.type).isEqualTo(SyncIntentTypes.SPLIT_ORDER)
        val guardado = fila.datos()
        assertThat(guardado.get("orderId").asString).isEqualTo(ORIGINAL)
        assertThat(guardado.getAsJsonArray("itemRefs").map { it.asString }).containsExactly(POZOLE.id)
        assertThat(guardado.get("importeCents").asLong).isEqualTo(8_910)
        assertThat(guardado.get("restoCents").asLong).isEqualTo(15_840)
        assertThat(guardado.get("sinAjustes").asBoolean).isFalse()
        assertThat(guardado.get("tableId").asString).isEqualTo(MESA)
        assertThat(guardado.get(SyncOutbox.DESCRIPCION_LOCAL).asString).isEqualTo("Mesa 4 · 1× Pozole")
        // La foto es de TODA la cuenta, no sólo de lo que se va: de ella salen la hoja y los importes mientras no haya internet.
        assertThat(guardado.get("renglones")).isEqualTo(
            JsonParser.parseString(
                """[{"id":"item-tacos","nombre":"Tacos","cantidad":1,"parteCents":11880},
                    {"id":"item-refresco","nombre":"Refresco","cantidad":1,"parteCents":3960,"combo":"combo-1"},
                    {"id":"item-pozole","nombre":"Pozole","cantidad":1,"parteCents":8910}]""",
            ),
        )
    }

    @Test
    fun `P1 al SERVIDOR sólo le llega lo suyo, y que rechace si la terminal está cobrando la cuenta`() = runBlocking<Unit> {
        outbox.enqueue(VENUE, SyncIntentTypes.CLEAR_TABLE, json("tableId" to "mesa-7"))
        servidor { pedido -> pedido.intents.map { if (it.type == SyncIntentTypes.SPLIT_ORDER) separada(it.id) else SyncIntentAck(it.id, "ACKED") } }

        separar(POZOLE)

        val (deOtraMesa, separacion) = enviados.single().intents.map { it.payload }
        assertThat(separacion.keySet())
            .containsExactly("orderId", "itemRefs", "newLocalOrderId", "importeCents", "sinAjustes", "rechazarSiCobraLaTerminal")
        assertThat(separacion.get("rechazarSiCobraLaTerminal")).isEqualTo(JsonPrimitive(true)) // el SERVIDOR no acepta un "true"
        assertThat(deOtraMesa.get("tableId").asString).isEqualTo("mesa-7") // sólo a la separación se le quitan sus datos
    }

    @Test
    fun `aceptada — la cuenta nueva llega con su id, su folio y su versión`() = runBlocking<Unit> {
        servidor { pedido -> pedido.intents.map { separada(it.id) } }

        assertThat(separar(POZOLE).getOrThrow())
            .isEqualTo(TableOpenOutcome("cuenta-nueva", "A-102", version = 3, isProvisional = false))
    }

    @Test
    fun `sin red — la cuenta nueva nace con la llave de la terminal y la separación espera en la cola`() = runBlocking<Unit> {
        sinRespuesta()

        val nueva = separar(POZOLE).getOrThrow()

        val llave = dao.pendingForVenue(VENUE).single().datos().get("newLocalOrderId").asString
        assertThat(nueva).isEqualTo(TableOpenOutcome(llave, orderNumber = null, version = 1, isProvisional = true))
    }

    @Test
    fun `P1 respuesta perdida — el segundo envío lleva la misma separación y la misma cuenta nueva`() = runBlocking<Unit> {
        sinRespuesta() // la petición sí salió: lo que se perdió fue la respuesta
        val nueva = separar(POZOLE).getOrThrow().orderId

        servidor { pedido -> pedido.intents.map { separada(it.id) } }
        outbox.replayNow(VENUE)

        val envios = enviados.map { it.intents.single() }
        assertThat(envios).hasSize(2)
        assertThat(envios.map { it.id }.distinct()).hasSize(1)
        assertThat(envios.map { it.payload.get("newLocalOrderId").asString }.distinct()).containsExactly(nueva)
    }

    @Test // Cuesta ~10 s de reloj real: es el tope.
    fun `SERVIDOR mudo — a los 10 segundos sale en espera y la separación sigue en la cola`() = runBlocking<Unit> {
        servidor {
            delay(60_000)
            emptyList()
        }

        val nueva = withTimeout(20_000) { separar(POZOLE) }.getOrThrow()

        assertThat(enviados).hasSize(1)
        assertThat(nueva.isProvisional).isTrue()
        assertThat(dao.pendingForVenue(VENUE)).hasSize(1)
    }

    @Test
    fun `P1 rechazada, también si la terminal está cobrando — sale el texto del SERVIDOR y no queda nada por revisar`() = runBlocking<Unit> {
        val rechazos = mapOf("ITEMS_NOT_RESOLVED" to "Uno de los productos ya no está.", "ORDER_CANCEL_BLOCKED_BY_TERMINAL_CHARGE" to COBRANDO)
        for ((codigo, texto) in rechazos) {
            servidor { pedido -> pedido.intents.map { SyncIntentAck(it.id, "REJECTED", codigo, texto) } }

            val fallo = separar(POZOLE).exceptionOrNull()

            assertThat(fallo).isInstanceOf(CuentaNoSeparadaException::class.java)
            assertThat(fallo).hasMessageThat().isEqualTo(texto)
            assertThat(dao.pendingForVenue(VENUE)).isEmpty()
            assertThat(outbox.rejectedIntents(VENUE)).isEmpty()
        }
    }

    @Test
    fun `P1 el SERVIDOR pide esperar — cada cuenta nueva sale en espera y las separaciones siguen en la cola`() = runBlocking<Unit> {
        // Corta el envío en la primera que no puede aplicar todavía: de las de atrás no dice nada.
        servidor { pedido -> listOf(SyncIntentAck(pedido.intents.first().id, "RETRY", "VERSION_CONFLICT", "La cuenta cambió.")) }

        val nuevas = listOf(separar(POZOLE), separar(REFRESCO)).map { it.getOrThrow() }

        assertThat(nuevas.map { it.isProvisional }).containsExactly(true, true)
        assertThat(dao.pendingForVenue(VENUE).map { it.datos().get("newLocalOrderId").asString }).isEqualTo(nuevas.map { it.orderId })
    }

    @Test
    fun `rechazo repetido, sin texto — se dice con su código`() = runBlocking<Unit> {
        servidor { pedido -> pedido.intents.map { SyncIntentAck(it.id, "REJECTED", errorCode = "ITEMS_NOT_RESOLVED") } }

        assertThat(separar(POZOLE).exceptionOrNull()).hasMessageThat().contains("ITEMS_NOT_RESOLVED")
    }

    @Test
    fun `P1 si no se pudo guardar en la terminal, lo dice y no separa`() = runBlocking<Unit> {
        servidor { pedido -> pedido.intents.map { separada(it.id) } }
        coEvery { dao.insertWithSeq(any()) } throws SQLiteFullException("disco lleno")

        val fallo = separar(POZOLE).exceptionOrNull()

        assertThat(fallo).isInstanceOf(CuentaNoSeparadaException::class.java)
        assertThat(fallo).hasMessageThat().isEqualTo(TablesRepository.SEPARACION_NO_GUARDADA)
        assertThat(enviados).isEmpty()
    }

    @Test
    fun `P1 si la cola no se puede leer, no separa`() = runBlocking<Unit> {
        servidor { pedido -> pedido.intents.map { separada(it.id) } }
        coEvery { dao.vivasQueMencionan(any(), any()) } throws SQLiteException("no abre")

        assertThat(separar(POZOLE).exceptionOrNull()).isInstanceOf(CuentaNoSeparadaException::class.java)
        assertThat(dao.allForVenue(VENUE)).isEmpty()
    }

    @Test
    fun `P1 nada elegido, todo elegido o uno que ya no está — no separa ni una parte`() = runBlocking<Unit> {
        servidor { pedido -> pedido.intents.map { separada(it.id) } }

        for (elegidos in listOf(emptySet(), setOf(TACOS.id, REFRESCO.id, POZOLE.id), setOf(POZOLE.id, "item-que-ya-no-está"))) {
            val fallo = repo.separarCuenta(VENUE, ORIGINAL, MESA, "Mesa 4", MESA_4, elegidos).exceptionOrNull()
            assertThat(fallo).isInstanceOf(CuentaNoSeparadaException::class.java)
        }
        assertThat(dao.allForVenue(VENUE)).isEmpty()
    }

    @Test
    fun `P1 si no se sabe cuánto le toca a cada parte, se separa sin importes`() = runBlocking<Unit> {
        sinRespuesta()

        separar(POZOLE, cuenta = MESA_4.copy(cobrable = false))
        separar(REFRESCO, cuenta = MESA_4.copy(renglones = listOf(TACOS, REFRESCO, POZOLE.copy(parteCents = null))))

        val guardados = dao.pendingForVenue(VENUE).map { it.datos() }
        assertThat(guardados).hasSize(2)
        assertThat(guardados.filter { it.has("importeCents") || it.has("restoCents") }).isEmpty()
    }

    // ── r1·7: no se sabe ────────────────────────────────────────────────────

    @Test
    fun `P1 la base no deja guardar un acuse — no se sabe, y volver a tocar no la separa dos veces`() = runBlocking<Unit> {
        val deOtraMesa = outbox.enqueue(VENUE, SyncIntentTypes.CLEAR_TABLE, json("tableId" to "mesa-7"))
        coEvery { dao.resolve(deOtraMesa, any(), any(), any(), any()) } throws SQLiteFullException("disco lleno")
        servidor { pedido -> pedido.intents.map { SyncIntentAck(it.id, if (it.id == deOtraMesa) "ACKED" else "RETRY") } }

        repeat(2) {
            val fallo = separar(POZOLE).exceptionOrNull()
            assertThat(fallo).isInstanceOf(SeparacionSinConfirmarException::class.java)
            assertThat(fallo).hasMessageThat()
                .isEqualTo("No se pudo confirmar si la cuenta se separó. Revisa «Mesa 4» antes de intentarlo otra vez.")
        }
        assertThat(dao.allForVenue(VENUE).filter { it.type == SyncIntentTypes.SPLIT_ORDER }).hasSize(1)
    }

    @Test
    fun `separar, deshacer y separar lo mismo otra vez sí se puede`() = runBlocking<Unit> {
        sinRespuesta()
        encolarDeshacer(separar(POZOLE).getOrThrow().orderId)

        assertThat(separar(POZOLE).getOrThrow().isProvisional).isTrue()
    }

    // ── Nada de la cuenta original le gana a su separación ──────────────────

    @Test
    fun `P1 con la separación en la cola y con red, la ronda sale detrás`() = runBlocking<Unit> {
        encolarSeparacion("K1", POZOLE.id)
        servidor { pedido -> pedido.intents.map { separada(it.id) } }
        coEvery { api.getOrder(VENUE, ORIGINAL) } returns Response.success(OrderDetailResponse(data = OrderDetail(id = ORIGINAL, version = 9)))

        val cafe = listOf(AddOrderItemRequest(productId = "café", quantity = 1))
        val cuenta = repo.addItems(VENUE, ORIGINAL, cafe, version = 7, soloAqui = json("valorLocal" to 45.00)).getOrThrow()

        assertThat(cuenta.version).isEqualTo(9)
        assertThat(enviados.single().intents.map { it.type }).containsExactly(SyncIntentTypes.SPLIT_ORDER, SyncIntentTypes.ADD_ITEMS).inOrder()
        assertThat(enviados.single().intents.last().payload.keySet()).containsExactly("orderId", "items") // lo que vale no viaja
    }

    @Test
    fun `P1 con la separación en la cola y con red, el descuento queda detrás`() =
        quedaDetras(SyncIntentTypes.APPLY_DISCOUNT) { repo.applyDiscount(VENUE, ORIGINAL, "descuento").getOrThrow().queued }

    @Test
    fun `P1 con la separación en la cola y con red, la cortesía de toda la cuenta queda detrás`() =
        quedaDetras(SyncIntentTypes.COMP_ORDER) { repo.compOrder(VENUE, ORIGINAL, emptyList(), "Cortesía", "mesero").getOrThrow().queued }

    @Test
    fun `P1 con la separación en la cola y con red, el cargo por servicio queda detrás`() =
        quedaDetras(SyncIntentTypes.APPLY_SERVICE_CHARGE) { repo.applyServiceCharge(VENUE, ORIGINAL, "cargo").getOrThrow().queued }

    @Test
    fun `P1 con la separación en la cola y con red, Por puesto queda detrás`() =
        quedaDetras(SyncIntentTypes.SPLIT_BY_SEAT) { repo.splitOrderBySeat(VENUE, ORIGINAL).getOrThrow().queued }

    private fun quedaDetras(tipo: String, accion: suspend () -> Boolean) = runBlocking<Unit> {
        encolarSeparacion("K1", POZOLE.id)

        assertThat(accion()).isTrue()

        assertThat(dao.pendingForVenue(VENUE).map { it.type }).containsExactly(SyncIntentTypes.SPLIT_ORDER, tipo).inOrder()
    }

    @Test
    fun `P1 detrás de la separación, lo que la cola no sabe hacer pide esperar a que se sincronice y no deja nada`() =
        pideEsperar { encolarSeparacion("K1", POZOLE.id) }

    @Test
    fun `P1 detrás de un Deshacer, lo mismo y con las mismas palabras`() = pideEsperar { encolarDeshacer("cuenta-nueva-ya-confirmada") }

    private fun pideEsperar(encolar: suspend () -> String) = runBlocking<Unit> {
        val enLaCola = encolar()

        val fallos = listOf(
            repo.applyDiscount(VENUE, ORIGINAL, "2x1", deCuenta = false),
            repo.compOrder(VENUE, ORIGINAL, listOf(TACOS.id), "Cortesía", "mesero"),
            repo.compOrder(VENUE, ORIGINAL, emptyList(), "Cortesía", "mesero", overrideToken = "permiso-del-gerente"), // no se gasta
            repo.removeDiscount(VENUE, ORIGINAL, "descuento"),
            repo.removeServiceCharge(VENUE, ORIGINAL, "cargo"),
        ).map { it.exceptionOrNull() }

        // Cada una conserva su tipo (con él la pantalla sabe que el texto es para el MESERO); el texto es el mismo, y cierto con y sin red.
        assertThat(fallos.map { it?.javaClass }).containsExactly(
            ScopedDiscountRequiresConnectionException::class.java,
            ItemCompRequiresConnectionException::class.java,
            ItemCompRequiresConnectionException::class.java,
            RemoveDiscountRequiresConnectionException::class.java,
            RemoveServiceChargeRequiresConnectionException::class.java,
        ).inOrder()
        assertThat(fallos.map { it?.message }.distinct())
            .containsExactly("Esta cuenta tiene un cambio por sincronizar: espera a que se sincronice e intenta otra vez.")
        assertThat(dao.allForVenue(VENUE).map { it.id }).containsExactly(enLaCola)
    }

    @Test
    fun `P1 con un Deshacer en la cola también queda detrás`() = runBlocking<Unit> {
        encolarDeshacer("cuenta-nueva-ya-confirmada")

        assertThat(repo.applyDiscount(VENUE, ORIGINAL, "descuento").getOrThrow().queued).isTrue()
    }

    @Test
    fun `P1 si la cola no se puede leer, el descuento no se adelanta`() = runBlocking<Unit> {
        coEvery { dao.vivasQueMencionan(any(), any()) } throws SQLiteException("no abre")

        // hz:nube0000:na12cf2a: ni sale ni se guarda. Sin leerla no se sabe si ya espera uno igual, ni qué se veía.
        assertThat(repo.applyDiscount(VENUE, ORIGINAL, "descuento").isFailure).isTrue()
        assertThat(dao.allForVenue(VENUE)).isEmpty()
    }

    @Test
    fun `la separación de otra mesa, una ya rechazada o una fusión normal no detienen a ésta`() = runBlocking<Unit> {
        encolarSeparacion("K-de-otra", "item-otro", de = "cuenta-de-otra-mesa")
        outbox.applyAck(encolarSeparacion("K1", POZOLE.id), SyncIntentEntity.STATUS_REJECTED, "ITEMS_NOT_RESOLVED")
        outbox.enqueue(VENUE, SyncIntentTypes.MERGE_ORDERS, json("orderId" to ORIGINAL, "sourceOrderId" to "cuenta-de-otra-mesa"))

        assertThat(repo.esperaSuSeparacion(VENUE, ORIGINAL)).isFalse()
    }

    // ── T2: la cuenta nueva, después de que sube ────────────────────────────

    @Test
    fun `P1 la separación sube con el trabajador — la cuenta nueva se reconoce y su efectivo sigue contando`() = runBlocking<Unit> {
        val separacion = encolarSeparacion("K1", POZOLE.id)
        servidor { listOf(separada(separacion)) }
        outbox.replayNow(VENUE)
        outbox.enqueue(VENUE, SyncIntentTypes.PAY_CASH, json("localOrderId" to "K1", "amountCents" to 8_910)) // cobrado antes de enterarse
        val saldos = SaldoDeMesaSinRed(outbox)

        assertThat(saldos.aperturaConfirmada(VENUE, "K1")).isEqualTo(AperturaConfirmada("cuenta-nueva", "A-102", 3))
        assertThat(saldos.pendienteDeSubir(VENUE, "cuenta-nueva")).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(saldos.pendienteDeSubir(VENUE, ORIGINAL)).isNull()
        assertThat(saldos.aperturasSubidas(VENUE)).isEqualTo(1) // con esto el plano sabe que el suyo es de antes

        servidor { pedido -> pedido.intents.map { SyncIntentAck(it.id, "ACKED") } }
        encolarDeshacer("K1")
        outbox.replayNow(VENUE)
        assertThat(saldos.aperturasSubidas(VENUE)).isEqualTo(2) // deshacerla también cambia las cuentas de la mesa
    }

    @Test
    fun `una mesa abierta sin red y separada muchas veces no olvida su efectivo sin subir`() = runBlocking<Unit> {
        servidor { pedido ->
            pedido.intents.map { if (it.type == SyncIntentTypes.OPEN_TABLE) SyncIntentAck(it.id, "ACKED", result = json("orderId" to ORIGINAL)) else separada(it.id) }
        }
        outbox.enqueue(VENUE, SyncIntentTypes.OPEN_TABLE, json("tableId" to MESA, "localOrderId" to "local-de-la-mesa"))
        for (vez in 1..6) encolarSeparacion("K$vez", "item-$vez")
        outbox.replayNow(VENUE)
        outbox.enqueue(VENUE, SyncIntentTypes.PAY_CASH, json("localOrderId" to "local-de-la-mesa", "amountCents" to 5_000))

        assertThat(SaldoDeMesaSinRed(outbox).pendienteDeSubir(VENUE, ORIGINAL)).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
    }

    @Test
    fun `una separación se encuentra por cualquiera de sus dos cuentas, haya quedado como haya quedado`() = runBlocking<Unit> {
        val yaSubio = encolarSeparacion("K1", POZOLE.id)
        outbox.applyAck(yaSubio, SyncIntentEntity.STATUS_ACKED, null)
        val resuelta = encolarSeparacion("K2", REFRESCO.id)
        outbox.applyAck(resuelta, SyncIntentEntity.STATUS_REJECTED, "ITEMS_NOT_RESOLVED")
        outbox.dismissRejected(VENUE, resuelta)
        val enEspera = encolarSeparacion("K3", TACOS.id)
        outbox.enqueue(VENUE, SyncIntentTypes.PAY_CASH, json("localOrderId" to "K1", "amountCents" to 8_910))

        assertThat(outbox.separacionesQueMencionan(VENUE, "K1").map { it.id }).containsExactly(yaSubio)
        assertThat(outbox.separacionesQueMencionan(VENUE, ORIGINAL).map { it.id }).containsExactly(yaSubio, resuelta, enEspera).inOrder()
        assertThat(outbox.separacionesQueMencionan("otra-sucursal", ORIGINAL)).isEmpty()
    }

    // ── Dobles ──────────────────────────────────────────────────────────────

    private suspend fun separar(vararg seVan: RenglonDeCuenta, cuenta: CuentaParaSeparar = MESA_4): Result<TableOpenOutcome> =
        repo.separarCuenta(VENUE, ORIGINAL, MESA, "Mesa 4", cuenta, seVan.map { it.id }.toSet())

    private suspend fun encolarSeparacion(nueva: String, item: String, de: String = ORIGINAL): String =
        outbox.enqueue(
            VENUE, SyncIntentTypes.SPLIT_ORDER,
            json("orderId" to de, "newLocalOrderId" to nueva).apply { add("itemRefs", JsonParser.parseString("""["$item"]""")) },
        )

    private suspend fun encolarDeshacer(nueva: String): String =
        outbox.enqueue(
            VENUE, SyncIntentTypes.MERGE_ORDERS,
            json("orderId" to ORIGINAL, "sourceLocalOrderId" to nueva).apply { addProperty("deshacerSeparacion", true) },
        )

    private fun servidor(contesta: suspend (SyncIntentsRequest) -> List<SyncIntentAck>) {
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            val pedido = secondArg<SyncIntentsRequest>()
            enviados += pedido
            Response.success(SyncIntentsResponse(data = contesta(pedido)))
        }
    }

    private fun sinRespuesta() = servidor { throw IOException("sin respuesta") }

    private fun separada(id: String) = SyncIntentAck(
        id, "ACKED",
        result = json("orderId" to ORIGINAL, "sourceVersion" to 8, "createdOrderId" to "cuenta-nueva", "createdOrderNumber" to "A-102", "createdVersion" to 3),
    )

    private fun json(vararg campos: Pair<String, Any>) = JsonObject().apply {
        for ((clave, valor) in campos) if (valor is Number) addProperty(clave, valor) else addProperty(clave, valor.toString())
    }

    private fun SyncIntentEntity.datos(): JsonObject = JsonParser.parseString(payloadJson).asJsonObject

    private companion object {
        const val VENUE = "venue-1"
        const val ORIGINAL = "cuenta-original"
        const val MESA = "mesa-4"
        const val COBRANDO =
            "Hay un cobro con tarjeta en curso en la terminal para esta cuenta y este cambio bajaría su total: espera a que termine."

        val TACOS = RenglonDeCuenta("item-tacos", "Tacos", cantidad = 1, parteCents = 11_880)
        val REFRESCO = RenglonDeCuenta("item-refresco", "Refresco", cantidad = 1, parteCents = 3_960, combo = "combo-1")
        val POZOLE = RenglonDeCuenta("item-pozole", "Pozole", cantidad = 1, parteCents = 8_910)
        val MESA_4 = CuentaParaSeparar(listOf(TACOS, REFRESCO, POZOLE), sinAjustes = false, cobrable = true)
    }
}
