package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.domain.automaticos.ponDeLaTabla
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.NetworkInfo
import com.jaac.avoqado_tpv.core.util.NetworkMonitor
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.tables.data.DineroDeTarjetaDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.data.EnvioDeRondas
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.RenglonDeCuenta
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.SepararCuenta
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddItemsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyDiscountResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyServiceChargeResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderResult
import com.jaac.avoqado_tpv.features.tables.data.api.dto.DiscountApplyResult
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersResult
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergedOrderSummary
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderDetailResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderMoneySummary
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderTotals
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SimpleSuccessResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentInput
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.TablesResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import okhttp3.ResponseBody.Companion.toResponseBody
import org.robolectric.Shadows.shadowOf
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal
import java.time.Duration

/** Para las pruebas que no son de separar: la cuenta nunca se puede separar ni viene de una separación. */
internal fun sinSeparar(): SepararCuenta = mockk {
    coEvery { revisar(any(), any(), any(), any()) } returns null
    coEvery { preguntar(any(), any()) } returns false
    coEvery { regresarSiNoSeSeparo(any(), any()) } returns null
    coEvery { paraDeshacer(any(), any(), any()) } returns null
    coEvery { conCobroPorSubir(any(), any()) } returns false
    coEvery { cobroPorSubir(any(), any(), any()) } returns null
}

/**
 * hz:14c40593:D5: la «Mesa 4» del plan (Tacos $118.80 + Refresco $39.60 + Pozole $89.10 = $247.50) con todo lo de la terminal DE VERDAD, de la
 * cola en Room a las pantallas, y un [ServidorDeMesas] que aplica cada fila en orden. La clase de prueba va con Robolectric: el hilo principal
 * es el de la prueba y su reloj sólo camina con [hasta] (al paso del real) y con [pasan].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MesaDePrueba(antes: MesaDePrueba? = null) {

    val servidor: ServidorDeMesas = antes?.servidor ?: ServidorDeMesas()
    val session = TableSession()
    val pendingCart = PendingRoundCart()
    val dineroDeTarjeta = mockk<DineroDeTarjetaDeLaCuenta>().also {
        coEvery { it.motivo(any(), any()) } returns null
        coEvery { it.fotoDeLaLibreta(any()) } returns emptyMap()
        every { it.anotarCuentaVista(any(), any()) } just Runs
        coEvery { it.yaSeRegistro(any()) } returns false
    }

    private val db: AvoqadoDatabase = antes?.db ?: Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val dao: SyncIntentDao = spyk(db.syncIntentDao())
    private val api = mockk<TablesApiService>().also { api ->
        coEvery { api.syncIntents(VENUE, any()) } coAnswers { servidor.recibir(secondArg()) }
        coEvery { api.getOrder(VENUE, any()) } coAnswers { servidor.leer(secondArg()) }
        coEvery { api.addItems(VENUE, any(), any()) } coAnswers { servidor.agregar(secondArg(), thirdArg()) }
        coEvery { api.clearTable(VENUE, any()) } coAnswers { servidor.liberar() }
        coEvery { api.mergeOrders(VENUE, any(), any(), any()) } coAnswers { servidor.juntar(secondArg(), thirdArg(), arg(3)) }
        coEvery { api.getTables(VENUE) } answers { servidor.plano() }
        coEvery { api.cancelOrder(VENUE, any(), any()) } throws IOException("sin red")
        coEvery { api.compOrder(VENUE, any(), any(), any()) } coAnswers { servidor.cambiar("cortesía", CompOrderResponse(data = CompOrderResult(secondArg()))) }
        coEvery { api.applyDiscount(VENUE, any(), any()) } coAnswers { servidor.cambiar("descuento", ApplyDiscountResponse(data = DiscountApplyResult())) }
        coEvery { api.applyCoupon(VENUE, any(), any()) } coAnswers { servidor.cambiar("cupón", ApplyDiscountResponse(data = DiscountApplyResult())) }
        coEvery { api.removeDiscount(VENUE, any(), any()) } coAnswers { servidor.cambiar("sin descuento", ApplyDiscountResponse(data = DiscountApplyResult())) }
        coEvery { api.applyServiceCharge(VENUE, any(), any()) } coAnswers { servidor.cambiar("cargo", ApplyServiceChargeResponse(data = OrderTotals())) }
        coEvery { api.removeServiceCharge(VENUE, any(), any()) } coAnswers { servidor.cambiar("sin cargo", ApplyServiceChargeResponse(data = OrderTotals())) }
    }
    private val secureStorage = mockk<SecureStorage>(relaxed = true).also {
        every { it.getSerialNumber() } returns "AVQD-PRUEBA"
        every { it.getFirmaDeAutor() } returns null
        every { it.getStaffId() } returns "staff-1"
    }
    val outbox = SyncOutbox(dao, api, secureStorage, shiftRepository = legacyShiftBoundaryFixture(), tableSession = session)
    val repository = TablesRepository(api, outbox, mockk<PermissionsRepository>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
    val saldos = SaldoDeMesaSinRed(outbox)
    val coordinador = TableSyncCoordinator(outbox, session, pendingCart)
    /** El PIN del gerente: mientras no se diga otra cosa, esta persona no lo necesita. */
    val gerente = mockk<AutorizacionDeGerente>(relaxed = true).also {
        coEvery { it.paraPermiso(any(), any(), any(), any(), any(), any()) } returns Autorizacion.NoHaceFalta
        coEvery { it.paraCortesia(any(), any(), any()) } returns Autorizacion.NoHaceFalta
    }
    private val separarCuenta = SepararCuenta(repository, saldos, pendingCart, dineroDeTarjeta, session, coordinador, gerente)
    private val cambiosDeRed = MutableSharedFlow<NetworkInfo>(extraBufferCapacity = 8)
    private val red = mockk<NetworkMonitor>().also {
        every { it.isConnected() } answers { servidor.conRed }
        every { it.networkStateFlow } returns cambiosDeRed
    }
    private val aparato = mockk<DeviceInfoManager>().also { every { it.getVenueId() } returns VENUE }
    private val socket = mockk<SocketManager>().also { every { it.events } returns MutableSharedFlow() }
    private val conexion = ConnectionStateManager()

    /** hz:2eb4740a:D14: el que decide los descuentos automáticos de verdad, con las reglas de la tabla compartida. */
    private val pon = ponDeLaTabla()
    private val abiertas = mutableListOf<ViewModel>()

    fun cerrar() {
        abiertas.forEach { it.viewModelScope.cancel() }
        db.close()
    }

    /** La app se cierra y se vuelve a abrir: sólo queda lo guardado en la terminal. */
    fun reabrir(): MesaDePrueba {
        abiertas.forEach { it.viewModelScope.cancel() }
        return MesaDePrueba(antes = this)
    }

    // ── Lo que hace el MESERO ───────────────────────────────────────────────

    /** Toca una cuenta de la mesa en el plano: la que todavía no sube, por su llave. */
    fun tocarEnElPlano(cuenta: String = ORIGINAL, lugar: Int = 1, cuentas: Int = 1) {
        if (cuenta in servidor.cuentas) {
            val version = if (servidor.conRed) servidor.cuentas.getValue(cuenta).version else VERSION_LEIDA
            session.start(TableSession.Active(tableId = MESA, tableNumber = "4", orderId = cuenta, version = version, lugar = lugar, cuentas = cuentas))
        } else {
            session.open(tableId = MESA, localOrderId = cuenta, tableNumber = "4", lugar = lugar, cuentas = cuentas)
        }
    }

    /** Entra a «Cobrar»: como en la app, cada entrada es una pantalla nueva y la de antes se va. */
    fun entrarACobrar(): TableCheckoutViewModel {
        abiertas.filterIsInstance<TableCheckoutViewModel>().forEach { it.viewModelScope.cancel() }
        return TableCheckoutViewModel(
            repository = repository, tableSession = session, tableSyncCoordinator = coordinador, networkMonitor = red, deviceInfoManager = aparato,
            saldoDeMesaSinRed = saldos, connectionStateManager = conexion, dineroDeTarjeta = dineroDeTarjeta, shiftRepository = mockk(relaxed = true),
            socketManager = socket, separarCuenta = separarCuenta,
        ).also { abiertas += it }
    }

    fun entrarAVerCuenta() = TableOrderViewModel(
        repository = repository, tableSession = session, pendingCart = pendingCart, tableSyncCoordinator = coordinador, syncOutbox = outbox,
        deviceInfoManager = aparato, secureStorage = secureStorage, networkMonitor = red, autorizacionDeGerente = gerente,
        saldoDeMesaSinRed = saldos, envioDeRondas = EnvioDeRondas(pendingCart, session, repository, outbox), socketManager = socket,
        connectionStateManager = conexion, separarCuenta = separarCuenta, ponAutomaticos = pon,
    ).also { abiertas += it }

    /** «Agregar productos»: el catálogo no hace falta, cada prueba toca el producto que quiere. */
    fun entrarAlMenu() = TableMenuViewModel(
        repository = repository, tableSession = session, pendingCart = pendingCart, deviceInfoManager = aparato,
        catalogoGuardado = mockk(relaxed = true) { coEvery { disponibles(any()) } returns emptyList() }, conexion = conexion, ponAutomaticos = pon,
    ).also { abiertas += it }

    /** «Por producto» con [seVan] y «Separar y cobrar»: regresa el «Cobrar» de la cuenta nueva. */
    fun separar(cobrar: TableCheckoutViewModel, vararg seVan: RenglonDeCuenta): TableCheckoutViewModel {
        abrirLaHoja(cobrar)
        cobrar.separar(seVan.map { it.id }.toSet())
        hasta("se separa") { cobrar.state.value.cuentaNueva }
        return entrarACobrar()
    }

    /** «Deshacer separación»: regresa el «Cobrar» de la cuenta original. */
    fun deshacer(cobrar: TableCheckoutViewModel): TableCheckoutViewModel {
        hasta("«Deshacer separación» se puede tocar") { cobrar.state.value.let { it.deshacer != null && it.motivoParaNoDeshacer == null } }
        cobrar.deshacer()
        hasta("se deshace") { cobrar.state.value.cuentaNueva }
        return entrarACobrar()
    }

    fun abrirLaHoja(cobrar: TableCheckoutViewModel) {
        hasta("«Por producto» se puede tocar") { cobrar.state.value.let { it.separable != null && it.motivoParaNoSeparar == null } }
        cobrar.abrirSeparar()
        hasta("se abre la hoja") { cobrar.state.value.separar != null }
    }

    /** «Efectivo» por [centavos], o por todo lo que falta. */
    fun pagarEnEfectivo(cobrar: TableCheckoutViewModel, centavos: Long? = null): CashReceiptSummary {
        hasta("«Efectivo» se puede tocar") { cobrar.state.value.let { it.remaining.signum() > 0 && it.efectivoBloqueadoPor == null } }
        val falta = cobrar.state.value.remaining
        cobrar.selectSplitType(if (centavos == null) CheckoutSplitType.FULLPAYMENT else CheckoutSplitType.CUSTOMAMOUNT)
        centavos?.let { cobrar.setCustomAmountInput(BigDecimal.valueOf(it, 2).toPlainString()) }
        cobrar.payCash(centavos?.let { BigDecimal.valueOf(it, 2) } ?: falta, restanteDeLaPantalla = falta)
        hasta("sale el recibo") { cobrar.state.value.cashReceipt != null }
        return cobrar.state.value.cashReceipt!!
    }

    fun ponerInternet(hay: Boolean) {
        servidor.conRed = hay
        cambiosDeRed.tryEmit(NetworkInfo(type = if (hay) NetworkType.WIFI else NetworkType.NONE, isMetered = false, isConnected = hay, signalStrength = null))
        hiloPrincipal.idle()
    }

    /** Lo que hace el trabajador cuando vuelve la conexión. */
    fun subirLaCola() = correr { coordinador.replay(VENUE) }

    // ── Lo que quedó en la terminal ─────────────────────────────────────────

    fun cola(): List<SyncIntentEntity> = correr { dao.allForVenue(VENUE) }
    fun tiposEnLaCola(): List<String> = cola().map { it.type }
    fun rechazadas(): List<String> = cola().filter { it.status == SyncIntentEntity.STATUS_REJECTED || it.status == SyncIntentEntity.STATUS_DISMISSED }.map { it.type }
    fun cobrosEnLaCola(): List<JsonObject> = cola().filter { it.type == SyncIntentTypes.PAY_CASH }.map { JsonParser.parseString(it.payloadJson).asJsonObject }
    fun encolar(tipo: String, payload: String): String = correr { outbox.enqueue(VENUE, tipo, JsonParser.parseString(payload).asJsonObject) }

    /** Lo que el plano enseña de la mesa mientras no sube: cada cuenta con lo que le falta. */
    fun cuentasDelPlano(): Map<String, String> =
        correr { saldos.cuentasSinSubir(VENUE, System.currentTimeMillis()) }.filter { !it.cerrada }.associate { it.cuenta.id to it.cuenta.porCobrar.toPlainString() }

    // ── El reloj ────────────────────────────────────────────────────────────

    private val hiloPrincipal get() = shadowOf(Looper.getMainLooper())

    /** Espera a que pase [que], con el reloj de la terminal al paso del real: lo que está programado para dentro de 5 s no se adelanta. */
    fun hasta(que: String, condicion: () -> Boolean) {
        val fin = System.nanoTime() + TOPE_REAL_NS
        while (!condicion()) {
            if (System.nanoTime() > fin) throw AssertionError("No pasó: $que. ${abiertas.joinToString { comoEsta(it) }}. SERVIDOR: ${servidor.comoEsta()}")
            hiloPrincipal.idleFor(Duration.ofMillis(PASO_MS))
            Thread.sleep(PASO_MS)
        }
    }

    private fun comoEsta(pantalla: ViewModel) = when (pantalla) {
        is TableCheckoutViewModel -> "«Cobrar»: ${pantalla.state.value.copy(check = null)}"
        is TableOrderViewModel -> "«Ver cuenta»: ${pantalla.check.value?.id} ${pantalla.saldoSinRed.value} ${pantalla.separable.value}"
        else -> pantalla.toString()
    }

    /** Pasan [segundos] en la terminal; Room alcanza a contestar entre paso y paso. */
    fun pasan(segundos: Int) = repeat(segundos * 4) {
        hiloPrincipal.idleFor(Duration.ofMillis(250))
        Thread.sleep(PASO_MS)
    }

    fun <T> correr(bloque: suspend () -> T): T {
        val tarea = CoroutineScope(Dispatchers.Main + SupervisorJob()).async { bloque() }
        hasta("termina") { tarea.isCompleted }
        return tarea.getCompleted()
    }

    companion object {
        const val VENUE = "venue-1"
        const val ORIGINAL = "cuenta-original"
        const val MESA = "mesa-4"
        const val VERSION_LEIDA = 7
        private const val TOPE_REAL_NS = 5_000_000_000L
        private const val PASO_MS = 5L

        val TACOS = RenglonDeCuenta("item-tacos", "Tacos", cantidad = 1, parteCents = 11_880)
        val REFRESCO = RenglonDeCuenta("item-refresco", "Refresco", cantidad = 1, parteCents = 3_960)
        val POZOLE = RenglonDeCuenta("item-pozole", "Pozole", cantidad = 1, parteCents = 8_910)

        /** La «Mesa 4 - 2» que otra terminal separó de la [ORIGINAL]. */
        fun cuentaSeparada(vararg renglones: RenglonDeCuenta) =
            ServidorDeMesas.Cuenta("A-102", 3, mutableListOf(*renglones), separadaDe = ORIGINAL to "llave-de-otra-terminal")

        fun SyncIntentInput.seLleva(renglon: RenglonDeCuenta) =
            type == SyncIntentTypes.SPLIT_ORDER && payload.getAsJsonArray("itemRefs").any { it.asString == renglon.id }
    }
}

/**
 * El SERVIDOR de una sola mesa: aplica las filas en orden, cada una una sola vez, y se corta en la primera que no puede contestar todavía. Una
 * separación que no procede deja su llave apuntando a la cuenta original: ahí cae lo que se cobró con ella.
 */
internal class ServidorDeMesas {

    class Cuenta(val folio: String, var version: Int, val renglones: MutableList<RenglonDeCuenta>, val separadaDe: Pair<String, String>? = null) {
        val pagos = mutableListOf<Long>()

        /** La cuenta con la que ésta se juntó: quedó cancelada. */
        var juntadaCon: String? = null
        val total get() = renglones.sumOf { it.parteCents!! }
        val debe get() = total - pagos.sum()
    }

    val cuentas = linkedMapOf(
        MesaDePrueba.ORIGINAL to
            Cuenta("A-101", MesaDePrueba.VERSION_LEIDA, mutableListOf(MesaDePrueba.TACOS, MesaDePrueba.REFRESCO, MesaDePrueba.POZOLE)),
    )
    var conRed = true

    /** El «no» del SERVIDOR a esa fila, con su texto. */
    var rechaza: (SyncIntentInput) -> String? = { null }

    /** Esa fila todavía la está haciendo: contesta «en curso» y corta ahí. */
    var enCurso: (SyncIntentInput) -> Boolean = { false }

    /** El «no» del SERVIDOR a juntar dos cuentas (`true` = deshacer), igual por la ruta directa que por la cola: código y texto. */
    var noJunta: (Boolean) -> Pair<String, String>? = { null }

    /** Lo que se pidió por la ruta directa de juntar, con el PIN de gerente que traía. */
    val juntadas = mutableListOf<Pair<MergeOrdersRequest, String?>>()

    /** Los cambios de importe que llegaron por su ruta directa: cortesía, descuentos y cargos. */
    val cambios = mutableListOf<String>()

    fun <T : Any> cambiar(cual: String, respuesta: T): Response<T> {
        if (!conRed) throw IOException("sin red")
        cambios += cual
        return Response.success(respuesta)
    }

    /** La respuesta de la ruta directa, ya con el cambio hecho: puede tardar o perderse. */
    var alContestarJuntar: suspend () -> Unit = {}

    /** Cada petición de la cola pasa antes por aquí: puede tardar, colgarse o perder la respuesta. */
    var alRecibir: suspend (SyncIntentsRequest) -> Unit = {}
    var alLeer: suspend () -> Unit = {}

    /** Otros campos que trae la cuenta leída. */
    var ademas: JsonObject.() -> Unit = {}

    var peticiones = 0
        private set
    var vecesQueSeLibero = 0
        private set

    private val deLaLlave = mutableMapOf<String, String>()
    private val acuses = mutableMapOf<String, SyncIntentAck>()

    /** El SERVIDOR tarda [ms] en separar: quien pregunta antes recibe «en curso». */
    fun tardaEnSeparar(ms: Long) {
        var listo: Long? = null
        enCurso = { it.type == SyncIntentTypes.SPLIT_ORDER && listo?.let { hora -> SystemClock.uptimeMillis() < hora } != false }
        alRecibir = {
            if (listo == null) {
                listo = SystemClock.uptimeMillis() + ms
                delay(ms)
            }
        }
    }

    suspend fun recibir(pedido: SyncIntentsRequest): Response<SyncIntentsResponse> {
        if (!conRed) throw IOException("sin red")
        peticiones++
        alRecibir(pedido)
        val contestadas = mutableListOf<SyncIntentAck>()
        for (fila in pedido.intents) {
            contestadas += if (enCurso(fila)) SyncIntentAck(fila.id, "RETRY", "INTENT_IN_PROGRESS") else acuses.getOrPut(fila.id) { aplicar(fila) }
            if (contestadas.last().isRetry) break
        }
        return Response.success(SyncIntentsResponse(data = contestadas))
    }

    private fun aplicar(fila: SyncIntentInput): SyncIntentAck {
        val datos = fila.payload
        fun no(codigo: String, texto: String? = null) = SyncIntentAck(fila.id, "REJECTED", codigo, texto)
        val id = datos.get("orderId")?.asString ?: datos.get("localOrderId")?.asString?.let { deLaLlave[it] ?: it }
        val cuenta = cuentas[id]
        rechaza(fila)?.let { texto ->
            if (fila.type == SyncIntentTypes.SPLIT_ORDER) deLaLlave[datos.get("newLocalOrderId").asString] = id!!
            return no("NO_SE_PUDO", texto)
        }
        return when {
            // La cuenta que se abre es la [ORIGINAL][MesaDePrueba.ORIGINAL], que ya trae lo de su ronda.
            fila.type == SyncIntentTypes.OPEN_TABLE -> {
                deLaLlave[datos.get("localOrderId").asString] = MesaDePrueba.ORIGINAL
                val suya = cuentas.getValue(MesaDePrueba.ORIGINAL)
                SyncIntentAck(fila.id, "ACKED", result = json("""{"orderId":"${MesaDePrueba.ORIGINAL}","orderNumber":"${suya.folio}","version":${suya.version}}"""))
            }
            fila.type == SyncIntentTypes.CLEAR_TABLE -> if (cuentas.values.any { it.debe > 0 }) no("TABLE_HAS_OPEN_ORDERS") else SyncIntentAck(fila.id, "ACKED")
            cuenta == null -> no("ORDER_NOT_FOUND")
            fila.type == SyncIntentTypes.ADD_ITEMS -> SyncIntentAck(fila.id, "ACKED", result = json("""{"orderId":"$id","version":${cuenta.version}}"""))
            fila.type == SyncIntentTypes.PAY_CASH -> {
                // Se cobra donde quedaron sus productos, y el acuse dice dónde fue.
                val suya = cuenta.juntadaCon?.let(cuentas::getValue) ?: cuenta
                suya.pagos += datos.get("amountCents").asLong
                suya.version++
                val aparte = cuenta.juntadaCon?.let { ""","cuentaAparte":{"orderId":"$it","orderNumber":"${suya.folio}"}""" }.orEmpty()
                SyncIntentAck(fila.id, "ACKED", result = json("""{"orderId":"$id","orderNumber":"${suya.folio}"$aparte}"""))
            }
            fila.type == SyncIntentTypes.SPLIT_ORDER -> {
                val llave = datos.get("newLocalOrderId").asString
                val pedidos = datos.getAsJsonArray("itemRefs").map { it.asString }
                val seVan = cuenta.renglones.filter { it.id in pedidos }
                if (seVan.size != pedidos.size || cuenta.pagos.isNotEmpty()) {
                    deLaLlave[llave] = id!!
                    return no("ITEMS_NOT_RESOLVED")
                }
                cuenta.renglones -= seVan
                cuenta.version++
                val nueva = "cuenta-nueva-${cuentas.size}"
                deLaLlave[llave] = nueva
                cuentas[nueva] = Cuenta("A-${101 + cuentas.size}", 3, seVan.toMutableList(), separadaDe = id!! to llave)
                val acuse = """{"orderId":"$id","sourceVersion":${cuenta.version},"createdOrderId":"$nueva","createdOrderNumber":"${cuentas.getValue(nueva).folio}","createdVersion":3}"""
                SyncIntentAck(fila.id, "ACKED", result = json(acuse))
            }
            fila.type == SyncIntentTypes.MERGE_ORDERS -> {
                noJunta(datos.has("deshacerSeparacion"))?.let { (codigo, texto) -> return no(codigo, texto) }
                val origen = datos.get("sourceOrderId")?.asString ?: deLaLlave[datos.get("sourceLocalOrderId").asString]
                if (cuentas[origen]?.takeIf { it !== cuenta } == null) return no("BUSINESS_RULE", "La cuenta de origen no existe.")
                seJuntan(origen!!, id!!)
                SyncIntentAck(fila.id, "ACKED", result = json("""{"orderId":"$id","version":${cuenta.version}}"""))
            }
            else -> no("NADIE_LO_ESPERABA_${fila.type}")
        }
    }

    /** [origen] se cierra y lo suyo pasa a [destino]; también si lo hace otra terminal. */
    fun seJuntan(origen: String, destino: String) {
        val seVa = cuentas.getValue(origen)
        val queda = cuentas.getValue(destino)
        queda.renglones += seVa.renglones
        queda.version++
        seVa.renglones.clear()
        seVa.juntadaCon = destino
    }

    /** La ruta directa: guarda el mismo recibo que la fila de la cola con esa llave. */
    suspend fun juntar(destino: String, pedido: MergeOrdersRequest, pin: String?): Response<MergeOrdersResponse> {
        if (!conRed) throw IOException("sin red")
        juntadas += pedido to pin
        val llave = pedido.httpOperation!!.id
        val datos = Gson().toJsonTree(pedido).asJsonObject.apply { addProperty("orderId", destino) }
        val acuse = acuses.getOrPut(llave) { aplicar(SyncIntentInput(llave, 0, SyncIntentTypes.MERGE_ORDERS, datos)) }
        alContestarJuntar()
        if (acuse.status != "ACKED") return Response.error(409, """{"code":"${acuse.errorCode}","message":"${acuse.message}"}""".toResponseBody())
        val quedo = cuentas.getValue(destino).run { OrderMoneySummary(destino, folio, BigDecimal.valueOf(total, 2), version) }
        val seFue = cuentas.getValue(pedido.sourceOrderId).run { MergedOrderSummary(pedido.sourceOrderId, folio) }
        return Response.success(MergeOrdersResponse(data = MergeOrdersResult(quedo, seFue)))
    }

    /** Las rondas que llegaron por la ruta directa, tal como viajan. */
    val rondas = mutableListOf<JsonObject>()
    var alAgregar: suspend () -> Unit = {}

    /** La ruta directa de «Enviar ronda». Como la de verdad, contesta la cuenta sin lo que sólo trae su lectura completa. */
    suspend fun agregar(id: String, pedido: AddItemsRequest): Response<OrderDetailResponse> {
        if (!conRed) throw IOException("sin red")
        rondas += Gson().toJsonTree(pedido).asJsonObject
        alAgregar()
        return Response.success(OrderDetailResponse(data = Gson().fromJson(json("""{"id":"$id","version":${++cuentas.getValue(id).version}}"""), OrderDetail::class.java)))
    }

    suspend fun leer(id: String): Response<OrderDetailResponse> {
        if (!conRed) throw IOException("sin red")
        alLeer()
        val cuenta = cuentas[id] ?: return Response.error(404, "{}".toResponseBody())
        fun pesos(centavos: Long) = BigDecimal.valueOf(centavos, 2)
        val pagada = cuenta.debe <= 0
        val leida = json(
            """{"id":"$id","orderNumber":"${cuenta.folio}","version":${cuenta.version},"status":"${if (pagada) "COMPLETED" else "CONFIRMED"}",
                "type":"DINE_IN","kitchenStatus":"PENDING","remainingBalance":${pesos(cuenta.debe)},
                "paymentStatus":"${if (pagada) "PAID" else "PENDING"}","subtotal":${pesos(cuenta.total)},"discountAmount":0,"serviceChargeAmount":0,"taxAmount":0,
                "tipAmount":0,"total":${pesos(cuenta.total)},"paidAmount":${pesos(cuenta.pagos.sum())},"amount_left":${pesos(cuenta.debe)},
                "tarjeta":{"estado":"ABIERTA","desglose":true,"renglones":[],"total":${pesos(cuenta.total)},"pagado":${pesos(cuenta.pagos.sum())},"enCurso":0,
                "restante":${pesos(cuenta.debe)}},"items":[],"payments":[],"paidItemIds":[],"orderDiscounts":[],"serviceCharges":[]}""",
        )
        for (renglon in cuenta.renglones) {
            leida.getAsJsonArray("items").add(
                json(
                    """{"id":"${renglon.id}","productName":"${renglon.nombre}","quantity":1,"unitPrice":${pesos(renglon.parteCents!!)},
                        "total":${pesos(renglon.parteCents)},"parteCents":${renglon.parteCents},"modifiers":[]}""",
                ),
            )
        }
        cuenta.pagos.forEachIndexed { i, pago ->
            leida.getAsJsonArray("payments").add(
                json("""{"id":"$id-pago-$i","amount":${pesos(pago)},"tipAmount":0,"method":"CASH","status":"COMPLETED","allocations":[]}"""),
            )
        }
        cuenta.separadaDe?.let { (de, llave) -> leida.add("separadaDe", json("""{"orderId":"$de","orderNumber":"A-101","newLocalOrderId":"$llave"}""")) }
        cuenta.juntadaCon?.let {
            leida.addProperty("status", "CANCELLED")
            leida.addProperty("paymentStatus", "PENDING")
            leida.addProperty("mergedIntoOrderId", it)
            leida.add("juntadaCon", json("""{"orderId":"$it","orderNumber":"${cuentas.getValue(it).folio}"}"""))
        }
        leida.ademas()
        return Response.success(OrderDetailResponse(data = Gson().fromJson(leida, OrderDetail::class.java)))
    }

    fun plano(): Response<TablesResponse> {
        if (!conRed) throw IOException("sin red")
        val abiertas = cuentas.filterValues { it.juntadaCon == null && it.debe > 0 }
            .map { (id, c) -> OpenCheckSummary(id, c.folio, itemCount = c.renglones.size, version = c.version) }
        return Response.success(TablesResponse(data = listOf(DiningTable(MesaDePrueba.MESA, "4", openOrders = abiertas))))
    }

    fun liberar(): Response<SimpleSuccessResponse> {
        if (!conRed) throw IOException("sin red")
        vecesQueSeLibero++
        return if (cuentas.values.any { it.debe > 0 }) Response.error(409, "{}".toResponseBody()) else Response.success(SimpleSuccessResponse())
    }

    fun comoEsta() = cuentas.entries.joinToString { (id, c) -> "$id v${c.version} ${c.renglones.map { it.nombre }} debe ${c.debe}" } + ", $peticiones peticiones"

    private fun json(texto: String): JsonObject = JsonParser.parseString(texto).asJsonObject
}
