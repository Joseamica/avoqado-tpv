package com.jaac.avoqado_tpv.features.tables.data

import android.os.SystemClock
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorCode
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorMessage
import com.jaac.avoqado_tpv.core.data.network.permisoRequeridoDe
import com.jaac.avoqado_tpv.core.data.network.textoDePermiso
import com.jaac.avoqado_tpv.core.data.network.variantes.datosDeFamiliaDeDto
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.api.CierreEnCeroApi
import com.jaac.avoqado_tpv.features.tables.data.api.CierreEnCeroRequest
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddItemsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyDiscountRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyTableCouponRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyServiceChargeRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.HttpOperationToken
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CancelOrderRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenTableRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderDetailResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ProductCatalogDto
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.data.sync.TablesSyncOutcome
import com.jaac.avoqado_tpv.features.tables.data.sync.classifyTablesSyncFailure
import com.jaac.avoqado_tpv.features.tables.domain.TiempoEnMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.ActiveStaffMember
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableDiscount
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableServiceCharge
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuCategory
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.Response
import timber.log.Timber
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repositorio de Mesas — dueño de [addItems]'s write-ahead (Plan C, Task 4;
 * endurecido por un fix P1 posterior — ver KDoc de [addItems]), la
 * separación que gobierna el módulo entero: **"sin red" es un intent
 * encolado y NUNCA un error; "el server rechazó" es un error normal y
 * NUNCA se encola.** Confundir los dos es el bug clásico de offline-first —
 * ver `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.3.
 *
 * Cada operación mutable de Mesas (hoy solo [addItems]; Tasks 5-8 agregan
 * `openTable`/`payCash`/etc. sobre este mismo repositorio) llama el endpoint
 * online directo (`tpv/…`), nunca `sync/intents` directamente — ese es solo
 * el camino de REPLAY del outbox ([SyncOutbox.replayNow]) — y convierte el
 * `Response<T>` de Retrofit a `Result<T>`, preservando el código HTTP en
 * [BackendHttpException] para que [classifyTablesSyncFailure] pueda
 * clasificar por código, nunca por texto.
 *
 * [classifyTablesSyncFailure] es un clasificador PROPIO de Mesas — a propósito
 * NO reusa `classifySyncFailure` de Pagos (Plan A). Pagos es permisivo ante la
 * duda (la tarjeta ya se cobró); Mesas es estricto ante la duda (nada
 * irreversible pasó todavía, así que un 401/403/500/desconocido se PROPAGA en
 * vez de disfrazarse de "guardado offline"). Ver KDoc de
 * [TablesSyncOutcome].
 */
@Singleton
class TablesRepository @Inject constructor(
    private val api: TablesApiService,
    private val syncOutbox: SyncOutbox,
    /**
     * Sólo para `tables:pay-any`: quién puede LIQUIDAR un cheque ajeno.
     *
     * Es el camino real de permisos de ESTA app — `GET /tpv/auth/permissions`,
     * que a diferencia del que consumen android/iOS **expande los comodines**
     * antes de mandar (`tpv.routes.ts` → `expandWildcards`). Consultado por
     * NOMBRE da igual: `tables:pay-any` llega literal. Aquí no hay `RoleManager`
     * y no se inventa uno: un gate por rol sería una SEGUNDA fuente de verdad
     * que se desincroniza sola en cuanto el venue use un Permission Set.
     */
    private val permissionsRepository: PermissionsRepository,
    /** hz:f0b1dac7:D1: el cierre en $0.00 en vivo ([cerrarEnCero]). */
    private val cierreEnCeroApi: CierreEnCeroApi,
    /** hz:2eb4740a:D13: los descuentos que se ponen solos bajan con el menú ([getProducts]). */
    private val reglasDeCaja: ReglasDeCaja,
) {
    private val gson = Gson()

    /**
     * Propiedad de mesa ("Solo el propietario puede modificar sus mesas") —
     * puerto de `avoqado-android/tables/data/TableServiceRepository.TableOwnership`
     * (Plan C, Task 7). Poblada por [getTables] desde el sobre `settings`/`viewer`
     * (server gap fix `a7d2f7b6`) — nunca por [openTable]/[addItems], que no
     * traen esos campos. Default `enforced = false` = "no aplica la regla",
     * NUNCA "bloqueado": un fallo de red o un server viejo sin estos campos no
     * debe dejar la pantalla en read-only por accidente.
     *
     * 🔴 Son DOS candados, no uno: [TableOwnership.isLockedForMe] rige EDITAR y
     * [TableOwnership.isLockedForPayment] rige COBRAR. El sobre del server sólo
     * alcanza para el primero; el segundo necesita `tables:pay-any`, que sale de
     * [PermissionsRepository] (ver el KDoc del campo `canPayAny`).
     */
    data class TableOwnership(
        val enforced: Boolean = false,
        val canManageAll: Boolean = true,
        val staffId: String? = null,
        /**
         * `tables:pay-any` — puedo LIQUIDAR el cheque de otro sin poder editarlo.
         *
         * NO viene del sobre del server: `viewer` sólo trae `canManageAllTables`,
         * que el server calcula con `DEFAULT_OWNERSHIP_OVERRIDES =
         * ['tables:manage-all']`, o sea el booleano de EDITAR. Sale de la lista
         * efectiva de permisos del login, vía [PermissionsRepository].
         */
        val canPayAny: Boolean = false,
    ) {
        /**
         * ¿Esta cuenta es intocable para mí? (la regla la refuerza el server;
         * esto pinta la UI). Rige EDITAR: rondas, descuentos, cortesías,
         * cancelar, mover, fusionar, separar, reasignar.
         */
        fun isLockedForMe(ownerId: String?): Boolean = enforced && !canManageAll && ownerId != null && ownerId != staffId

        /**
         * ¿No puedo ni COBRARLA?
         *
         * 🔴 Editar y cobrar dejaron de ser la misma pregunta — este archivo
         * decía "espejo EXACTO de `isLockedForMe` en android" y ya NO era cierto:
         * android partió el candado en dos y la TPV se quedó atrás. El server
         * exime la ruta de cobro de la propiedad de mesa con `tables:pay-any`
         * (`PAYMENT_OWNERSHIP_OVERRIDES`, y el reducer de `PAY_CASH` lo aplica en
         * `sync.mobile.service.ts`), así que la caja liquida cualquier cheque sin
         * ganar el derecho a tocarlo. Mientras "Pagar" colgó de [isLockedForMe],
         * el botón **ni se pintaba** para un CASHIER: la llamada nunca salía, el
         * 403 nunca llegaba y no quedaba rastro en el log del server.
         *
         * Espejo EXACTO de `isLockedForPayment` en android
         * (`TableServiceRepository.kt`) y iOS (`TableServiceRepository.swift`).
         */
        fun isLockedForPayment(ownerId: String?): Boolean = isLockedForMe(ownerId) && !canPayAny
    }

    private val _ownership = MutableStateFlow(TableOwnership())
    val ownership: StateFlow<TableOwnership> = _ownership.asStateFlow()

    /** hz:5930cb52:D1: con qué entrada se calculó. Si la misma persona sale y vuelve a entrar, su lista puede ser otra. */
    @Volatile private var entradaDeLaPropiedad = 0

    /**
     * hz:9a3fa1e1:D4: lo que el plano guardado dice de la sucursal mientras el SERVIDOR no contesta: los colores por tiempo y de quién es
     * cada mesa, visto por quien usa la terminal AHORA, no por quien lo guardó. Lo que el SERVIDOR ya dijo en este arranque se queda.
     */
    fun usarElGuardado(plano: PlanoGuardado.Plano, staffId: String?) {
        _tiempoEnMesa.update { if (it.ajuste == null) it.copy(ajuste = plano.colores) else it }
        val entrada = permissionsRepository.vecesRepuesta
        if (staffId != null && _ownership.value.staffId == staffId && entrada == entradaDeLaPropiedad) return
        entradaDeLaPropiedad = entrada
        val permisos = permissionsRepository.ultimaListaGuardada().orEmpty()
        _ownership.value = TableOwnership(
            enforced = plano.mesasPorMesero,
            canManageAll = PERMISSION_MANAGE_ALL in permisos,
            staffId = staffId,
            canPayAny = PERMISSION_PAY_ANY in permisos,
        )
    }

    private val turnosDelPlano = AtomicLong()
    private val _tiempoEnMesa = MutableStateFlow(TiempoEnMesa())

    /** hz:d9cc7052:D2: con qué minutos y con qué hora se pinta el plano. Lo pone cada [getTables]; sin red se queda el último. */
    val tiempoEnMesa: StateFlow<TiempoEnMesa> = _tiempoEnMesa.asStateFlow()

    /**
     * `GET tpv/venues/{venueId}/tables` — el plano en vivo (Plan C, Task 6).
     * Lectura pura: a diferencia de [addItems], una falla aquí NUNCA se
     * encola — no hay ningún intent que reproducir por leer el plano, solo
     * éxito o fallo. El offline-first de LECTURA (seguir mostrando la última
     * copia buena cuando el refresco falla) vive en
     * [com.jaac.avoqado_tpv.features.tables.presentation.TablesViewModel],
     * no aquí — este método solo reporta qué pasó.
     */
    suspend fun getTables(venueId: String): Result<List<DiningTable>> = try {
        val turno = turnosDelPlano.incrementAndGet()
        val response = api.getTables(venueId)
        val body = response.body()
        val data = body?.data
        if (response.isSuccessful && data != null) {
            val ajuste = body.settings?.tableTimeColors
            val encendidaEnMs = response.headers().getDate("Date")?.let { it.time - SystemClock.elapsedRealtime() }
            _tiempoEnMesa.update { ultimo ->
                val esElMasNuevo = ajuste != null && turno > ultimo.turno
                TiempoEnMesa(
                    ajuste = if (esElMasNuevo) ajuste else ultimo.ajuste,
                    turno = if (esElMasNuevo) turno else ultimo.turno,
                    // La espera de la red sólo puede atrasar esta hora: la más adelantada es la buena, y una mesa nunca regresa de color.
                    encendidaEnMs = listOfNotNull(encendidaEnMs, ultimo.encendidaEnMs).maxOrNull(),
                )
            }
            // Side-effect deliberado: cada refresco del plano es también la
            // fuente MÁS FRESCA de propiedad de mesa — ni [openTable] ni
            // [addItems] traen `settings`/`viewer`, así que si no se captura
            // aquí no hay otro lugar que lo haga.
            _ownership.value = TableOwnership(
                enforced = body.settings?.enforceTableOwnership ?: false,
                canManageAll = body.viewer?.canManageAllTables ?: true,
                staffId = body.viewer?.staffId,
                // Se recalcula en cada refresco en vez de cachearse: la lista de
                // permisos ya tiene su propio cache (5 min) y su propio
                // stale-while-revalidate. Si no se puede resolver, `false` deja
                // EXACTAMENTE el comportamiento anterior (sólo `tables:manage-all`
                // se salta el candado) — degradar, jamás abrir de más.
                canPayAny = permissionsRepository.hasPermission(PERMISSION_PAY_ANY),
            )
            entradaDeLaPropiedad = permissionsRepository.vecesRepuesta
            Result.success(data)
        } else {
            Result.failure(
                BackendHttpException(
                    statusCode = response.code(),
                    message = parseBackendErrorMessage(response.errorBody()?.string(), response.message()),
                ),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getTables (venue=%s)", venueId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getTables (venue=%s)", venueId)
        Result.failure(e)
    }

    /**
     * `GET tpv/venues/{venueId}/floor-elements` — decoración del canvas
     * (paredes, barra, área de servicio, puertas, etiquetas). Mismo criterio
     * de lectura pura que [getTables].
     */
    suspend fun getFloorElements(venueId: String): Result<List<FloorElement>> = try {
        val response = api.getFloorElements(venueId)
        val data = response.body()?.data
        if (response.isSuccessful && data != null) {
            Result.success(data)
        } else {
            Result.failure(
                BackendHttpException(
                    statusCode = response.code(),
                    message = parseBackendErrorMessage(response.errorBody()?.string(), response.message()),
                ),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getFloorElements (venue=%s)", venueId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getFloorElements (venue=%s)", venueId)
        Result.failure(e)
    }

    /**
     * `GET tpv/venues/{venueId}/orders/{orderId}` — el cheque completo (Plan C,
     * Task 7). Lectura pura, igual criterio que [getTables]: nunca se encola.
     * Usado para la carga inicial de `TableOrderScreen` y para recargar tras un
     * `VERSION_CONFLICT` (409) de [addItems].
     */
    suspend fun getOrder(venueId: String, orderId: String): Result<OrderDetail> = try {
        api.getOrder(venueId, orderId).toOrderDetailResult()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getOrder (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getOrder (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    }

    /**
     * `POST tpv/venues/{venueId}/tables/{tableId}/open` — abre una mesa (Plan C,
     * Task 7). `assignTable` (el servicio detrás de esta ruta, tanto online como
     * en el reducer de replay) es idempotente POR MESA: si la mesa ya tiene una
     * orden activa, la reusa en vez de crear una segunda — así que, a diferencia
     * de [addItems], este método NO necesita el patrón write-ahead: un
     * DROP_RESPONSE que reintente offline sobre la MISMA mesa jamás duplica la
     * orden, el server regresa la misma que ya existía.
     *
     * - Éxito online: [TableOpenOutcome.isProvisional] = false, con el id/version
     *   reales del server.
     * - Infraestructura transitoria ([TablesSyncOutcome.Retryable]): se encola un
     *   intent `OPEN_TABLE` con un UUID local recién generado y se regresa éxito
     *   con ese UUID como `orderId` provisional — el caller ([TableSession.open])
     *   arranca la sesión provisional; [TableSyncCoordinator] la promueve cuando
     *   llegue el ack.
     * - Rechazo de negocio (403 `TABLE_OWNED_BY_OTHER`, 404 mesa no existe, etc.)
     *   o throwable desconocido: se propaga tal cual, nunca se abre offline.
     *
     * [lugarDeBarra] (hz:9a3fa1e1:D4, N86 23-dic): ahí el SERVIDOR nunca reusa la cuenta viva, porque es de OTRO cliente. Si se perdía la
     * respuesta, la cola abría otra y quedaban dos «Rosa», una vacía. Va siempre por la cola, como en el POS: con la misma llave, una sola.
     */
    suspend fun openTable(
        venueId: String,
        tableId: String,
        covers: Int,
        nombre: String? = null,
        lugarDeBarra: Boolean = false,
    ): Result<TableOpenOutcome> {
        if (lugarDeBarra) return abrirLugarDeBarra(venueId, tableId, covers, nombre)
        val onlineResult = try {
            api.openTable(venueId, tableId, OpenTableRequest(covers, nombre)).toOpenedOrderResult()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en openTable (venue=%s, table=%s) — se abrirá offline", venueId, tableId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en openTable (venue=%s, table=%s)", venueId, tableId)
            Result.failure(e)
        }

        if (onlineResult.isSuccess) return onlineResult

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                val localOrderId = encolarApertura(venueId, tableId, covers, nombre)
                Timber.i("📤 [Tables] Sin conexión — OPEN_TABLE encolado (venue=%s, table=%s)", venueId, tableId)
                Result.success(TableOpenOutcome(orderId = localOrderId, orderNumber = null, version = 1, isProvisional = true))
            }

            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("openTable sin causa"))
        }
    }

    /** Deja la apertura en la cola y devuelve el id local de la cuenta. */
    private suspend fun encolarApertura(
        venueId: String,
        tableId: String,
        covers: Int,
        nombre: String?,
        intentId: String = UUID.randomUUID().toString(),
    ): String {
        val localOrderId = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            addProperty("tableId", tableId)
            addProperty("covers", covers)
            addProperty("localOrderId", localOrderId)
            if (nombre != null) addProperty("customerName", nombre)
        }
        syncOutbox.enqueue(venueId, SyncIntentTypes.OPEN_TABLE, payload, id = intentId)
        return localOrderId
    }

    /** Mismo patrón que [moveOrder]: se guarda, se manda y se espera su acuse con tope; sin acuse, la cuenta sigue con su id local. */
    private suspend fun abrirLugarDeBarra(venueId: String, tableId: String, covers: Int, nombre: String?): Result<TableOpenOutcome> {
        val intentId = UUID.randomUUID().toString()
        val localOrderId = try {
            encolarApertura(venueId, tableId, covers, nombre, intentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] No se pudo guardar la apertura (venue=%s, table=%s)", venueId, tableId)
            return Result.failure(e)
        }
        val ack = acuseConTope(venueId, intentId)
        val orderId = ack?.takeIf { it.isAcked }?.result?.stringOrNull("orderId")
        return when {
            ack?.isRejected == true -> {
                syncOutbox.dismissRejected(venueId, intentId) // se lo dice la hoja: no queda nada que un gerente revise
                val porque = if (ack.errorCode == "PERMISSION_DENIED") "No tienes permiso para abrir cuentas. Pide a un gerente que la abra." else ack.message
                Result.failure(BackendHttpException(400, porque?.takeIf { it.isNotBlank() } ?: "No se pudo abrir la cuenta", errorCode = ack.errorCode))
            }
            orderId != null -> Result.success(
                TableOpenOutcome(
                    orderId = orderId,
                    orderNumber = ack.result?.stringOrNull("orderNumber"),
                    version = ack.result?.intOrNull("version") ?: 1,
                    isProvisional = false,
                    isNewOrder = ack.result?.booleanOrNull("isNewOrder") ?: true,
                ),
            )
            else -> Result.success(TableOpenOutcome(orderId = localOrderId, orderNumber = null, version = 1, isProvisional = true))
        }
    }

    private fun Response<com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenTableResponse>.toOpenedOrderResult(): Result<TableOpenOutcome> {
        val data = body()?.data
        val order = data?.order
        return if (isSuccessful && order != null) {
            Result.success(TableOpenOutcome(order.id, order.orderNumber, order.version, isProvisional = false, isNewOrder = data.isNewOrder))
        } else {
            val cuerpo = errorBody()?.string()
            Result.failure(
                BackendHttpException(
                    statusCode = code(),
                    message = parseBackendErrorMessage(cuerpo, message()),
                    errorCode = parseBackendErrorCode(cuerpo),
                ),
            )
        }
    }

    /**
     * `GET tpv/venues/{venueId}/products` — catálogo para `TableMenuScreen`
     * (Plan C, Task 7). Lectura pura. `includeModifiers`/`includeRecipe` quedan
     * en su default del server (ambos ON) — el grid de mesas SÍ necesita
     * `modifierGroups` para el sheet de modificadores.
     */
    suspend fun getProducts(venueId: String): Result<List<MenuProduct>> = try {
        val marca = reglasDeCaja.marcaDeSalida()
        val response = api.getProducts(venueId)
        val data = response.body()?.data
        val catalogAt = response.body()?.catalogAt
        if (response.isSuccessful && data != null) {
            // hz:d5513640:D1: lo de una categoría desactivada en el panel no se ofrece, igual que en el menú guardado
            // ([CatalogoGuardado.disponibles]). Sin categoría, se vende.
            val productos = data.filter { it.active && it.category?.active != false }.map { it.toMenuProduct(catalogAt) }
            // Antes de devolverlos: ninguno se puede agregar sin que la terminal ya sepa su descuento.
            reglasDeCaja.guardar(venueId, response.body()?.automaticos, catalogAt, marca.alSalir(response.raw().sentRequestAtMillis))
            Result.success(productos)
        } else {
            Result.failure(
                BackendHttpException(
                    statusCode = response.code(),
                    message = parseBackendErrorMessage(response.errorBody()?.string(), response.message()),
                ),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getProducts (venue=%s)", venueId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getProducts (venue=%s)", venueId)
        Result.failure(e)
    }

    /** `GET tpv/venues/{venueId}/categories` — arreglo plano, sin sobre `{success,data}`. */
    suspend fun getCategories(venueId: String): Result<List<MenuCategory>> = try {
        val response = api.getCategories(venueId)
        val data = response.body()
        if (response.isSuccessful && data != null) {
            Result.success(
                data.filter { it.active }
                    .sortedWith(compareBy({ it.displayOrder ?: 0 }, { it.id })) // el mismo desempate que el menú guardado
                    .map { MenuCategory(id = it.id, name = it.name, displayOrder = it.displayOrder ?: 0, color = it.color, active = it.active) },
            )
        } else {
            Result.failure(
                BackendHttpException(
                    statusCode = response.code(),
                    message = parseBackendErrorMessage(response.errorBody()?.string(), response.message()),
                ),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getCategories (venue=%s)", venueId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getCategories (venue=%s)", venueId)
        Result.failure(e)
    }

    /**
     * `PATCH tpv/venues/{venueId}/orders/{orderId}/items` — envía una ronda.
     *
     * 🔴 P1 fix (auditoría independiente): el outbox de Mesas debe ser
     * write-ahead DE VERDAD — el intent se persiste ANTES de intentar el
     * camino online, no solo después de que ese intento falle. La versión
     * anterior llamaba al server primero y solo creaba el intent si esa
     * llamada fallaba; si el server SÍ aplicaba la ronda pero la respuesta se
     * perdía en el camino (`IOException` de lectura — DROP_RESPONSE), esta
     * función lo interpretaba como "sin red", encolaba un intent NUEVO sin
     * ninguna relación con el intento perdido, y el replay de ESE intent
     * agregaba la ronda una SEGUNDA vez — el server no tenía forma de
     * reconocer que ya la había aplicado porque el intento online nunca
     * mandó ninguna llave de idempotencia.
     *
     * El fix: [intentId] se genera y el intent se escribe ([SyncOutbox.enqueue])
     * ANTES de la primera llamada online, con el MISMO `externalId` por línea
     * (`sync:<intentId>:<idx>`, igual formato que el fallback de
     * `applyAddItems` en `avoqado-server/src/services/mobile/sync.mobile.service.ts`)
     * incrustado tanto en lo que se manda online como en lo que queda
     * encolado — si la respuesta del intento online se pierde, el replay
     * reproduce EXACTAMENTE la misma llave, así que el server (cuando su
     * schema la acepte también en la ruta online — ver nota abajo) dedupea
     * por `externalId` en vez de duplicar.
     *
     * - Éxito online: el intent write-ahead ya no hace falta —
     *   [SyncOutbox.discardPending] lo borra (nunca se reproduce) y regresa
     *   el `OrderDetail` real del server, CAS incluido.
     * - Sin red (excepción de transporte) o 502/503/504/408/429
     *   (infraestructura transitoria, ver [TablesSyncOutcome.Retryable]): el
     *   intent YA está escrito — no hay nada más que hacer aquí, se deja
     *   PENDING y se regresa éxito con un `OrderDetail` OPTIMISTA — el mesero
     *   sigue viendo su ronda como enviada, el outbox drena solo.
     * - 403 (permiso — el usuario debe verlo; el 401 es la sesión y se queda en la cola), cualquier otro
     *   4xx (rechazo de negocio, incluye 400/404/422 permanentes; el 409 de
     *   `version` no: ese lo resuelve [resolverRondaConLaCola]), 500 (podría
     *   ser un bug real del server): el intent
     *   write-ahead queda RECHAZADO (nada que reproducir) y el error se propaga
     *   TAL CUAL — encolarlo reintentaría para siempre contra algo que no va
     *   a cambiar solo; la pantalla (Task 7) es quien debe recargar la cuenta y avisar.
     * - Un throwable desconocido (bug propio): no se sabe si llegó. Decide
     *   [resolverRondaConLaCola], con la MISMA ronda: devolverla a «Por enviar»
     *   la mandaba doble (hz:9a3fa1e1:D4).
     *
     * El `OrderDetail` optimista de fallback solo describe la RONDA nueva
     * (no el cheque completo — este repositorio no mantiene un caché local
     * del pedido) porque `items` es toda la información con la que cuenta
     * esta función. Fusionarlo con el estado real del cheque es
     * responsabilidad de quien tiene esa vista completa (`TableSession` /
     * `TableOrderViewModel`, Tasks 5 y 7).
     *
     * [soloAqui]: lo que la fila guarda para esta terminal y no viaja (ver `SyncOutbox.toWire`).
     */
    suspend fun addItems(
        venueId: String,
        orderId: String,
        items: List<AddOrderItemRequest>,
        version: Int,
        intentId: String = UUID.randomUUID().toString(),
        soloAqui: JsonObject? = null,
    ): Result<OrderDetail> {
        val itemsWithKey = items.mapIndexed { index, item ->
            item.copy(externalId = item.externalId ?: "sync:$intentId:$index")
        }
        val payload = gson.toJsonTree(AddItemsIntentPayload(orderId = orderId, items = itemsWithKey)).asJsonObject
        soloAqui?.entrySet()?.forEach { (campo, valor) -> payload.add(campo, valor) }

        // Write-ahead: el intent existe ANTES de que exista ningún intento
        // online — ver KDoc arriba para el bug exacto que esto cierra.
        try {
            syncOutbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, payload, id = intentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(RondaNoGuardadaException(e)) // no salió de la terminal (hz:403fe421:D6, Codex r5 #1)
        }
        if (esperaSuSeparacion(venueId, orderId)) return resolverRondaConLaCola(venueId, orderId, intentId, itemsWithKey)

        val onlineResult = callAddItems(venueId, orderId, itemsWithKey, version)
        if (onlineResult.isSuccess) {
            onlineResult.getOrNull()?.priceChanges?.let { syncOutbox.avisarPreciosCobrados(orderId, it) }
            // El intento online SÍ llegó — el intent write-ahead era solo la
            // red de seguridad, se descarta para que el outbox no lo reproduzca.
            try {
                syncOutbox.discardPending(intentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "⚠️ [Tables] La ronda %s ya llegó pero sigue en la cola: el SERVIDOR la reconoce por su llave", intentId)
            }
            return onlineResult
        }

        val fallo = onlineResult.exceptionOrNull()
        // Ni la red ni un «no» del SERVIDOR: puede ser su «sí», que esta versión no supo leer (PAX, 23-dic). Tampoco prueba que no llegó.
        val noSeEntendio = fallo !is IOException && (fallo as? BackendHttpException)?.let { it.statusCode >= 400 } != true
        if (noSeEntendio || fallo is BackendHttpException && fallo.errorCode == VERSION_CONFLICT) {
            return resolverRondaConLaCola(venueId, orderId, intentId, itemsWithKey)
        }

        // 401: la sesión caducó, no es un «no» a la ronda. Se queda en la cola y sube sola después del PIN (Codex r6 #3).
        val caducoLaSesion = fallo is BackendHttpException && fallo.statusCode == 401
        if (!caducoLaSesion && classifyTablesSyncFailure(fallo) !is TablesSyncOutcome.Retryable) {
            return rondaRechazada(venueId, orderId, intentId, itemsWithKey, fallo ?: IllegalStateException("addItems sin causa"))
        }
        // El intent ya está escrito: el próximo replay lo reproduce solo. Si la cola ya la entregó mientras esta petición fallaba, está en
        // la cuenta y no «Por sincronizar» (Codex r6 #6).
        val yaEntro = try {
            syncOutbox.leer(venueId, intentId)?.status == SyncIntentEntity.STATUS_ACKED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        Timber.i("📤 [Tables] ADD_ITEMS sin respuesta útil (venue=%s): %s", venueId, if (yaEntro) "ya lo entregó la cola" else "sigue encolado")
        return Result.success(if (yaEntro) OrderDetail(id = orderId) else optimisticAddItemsResult(orderId, itemsWithKey))
    }

    /**
     * El SERVIDOR no aceptó la ronda (o el fallo es desconocido): queda en «Acciones rechazadas» y de ahí la saca [EnvioDeRondas] si el
     * mesero la tiene enfrente. Manda cómo quedó la fila: si la cola la entregó mientras tanto, sí entró (devolverla la mandaría doble); si
     * el rechazo no se pudo guardar, la cola vuelve a preguntar con la misma llave.
     */
    private suspend fun rondaRechazada(
        venueId: String,
        orderId: String,
        intentId: String,
        items: List<AddOrderItemRequest>,
        error: Throwable,
    ): Result<OrderDetail> =
        when (syncOutbox.rechazar(venueId, intentId, (error as? BackendHttpException)?.errorCode, error.message)) {
            SyncIntentEntity.STATUS_ACKED -> Result.success(OrderDetail(id = orderId))
            SyncIntentEntity.STATUS_PENDING -> Result.success(optimisticAddItemsResult(orderId, items))
            else -> Result.failure(error)
        }

    /**
     * hz:ad478f92:D1: un choque de versión (o una respuesta que no se entendió) no prueba que la ronda no llegó. La pudo entregar la cola mientras el envío directo
     * seguía en camino, u OkHttp al repetir la petición tras perder la respuesta. Antes se quedaba en «Por enviar» y el segundo
     * «Enviar ronda» salía con llaves nuevas: doble en la cuenta. Se le pregunta a la cola, como el efectivo ([payCash], D19): manda
     * la MISMA ronda con sus mismas llaves, así que si ya estaba el SERVIDOR la reconoce, y si no, entra sobre la cuenta vigente.
     */
    private suspend fun resolverRondaConLaCola(
        venueId: String,
        orderId: String,
        intentId: String,
        items: List<AddOrderItemRequest>,
    ): Result<OrderDetail> = when (val desenlace = syncOutbox.resolverSinEsperarDeMas(venueId, intentId)) {
        is SyncOutbox.DesenlaceDelIntent.Aceptado ->
            Result.success(
                getOrder(venueId, orderId).getOrElse {
                    // Ya está en la cuenta aunque no se pudo leer: es un envío bueno, con la versión del acuse (Codex r5 #5).
                    OrderDetail(id = orderId, version = runCatching { desenlace.result?.get("version")?.asInt }.getOrNull() ?: 0)
                },
            )
        SyncOutbox.DesenlaceDelIntent.EnEspera -> Result.success(optimisticAddItemsResult(orderId, items))
        // La respuesta de la cola pudo no quedar guardada: [rondaRechazada] decide con la fila (Codex r6 #4).
        is SyncOutbox.DesenlaceDelIntent.Rechazado -> rondaRechazada(
            venueId, orderId, intentId, items,
            BackendHttpException(400, desenlace.message?.takeIf { it.isNotBlank() } ?: "El servidor no aceptó la ronda", errorCode = desenlace.errorCode),
        )
        is SyncOutbox.DesenlaceDelIntent.NoSeSabe -> {
            // La ronda se escribió en la cola antes de mandarla y ahí sigue: la manda la cola, con las mismas llaves. Devolverla a
            // «Por enviar» dejaba mandarla otra vez con llaves nuevas (Codex r1 #1).
            Timber.e("❌ [Tables] Ronda %s sin desenlace conocido: %s", intentId, desenlace.motivo)
            Result.success(optimisticAddItemsResult(orderId, items))
        }
    }

    private suspend fun callAddItems(
        venueId: String,
        orderId: String,
        items: List<AddOrderItemRequest>,
        version: Int,
    ): Result<OrderDetail> = try {
        api.addItems(venueId, orderId, AddItemsRequest(items = items, version = version)).toOrderDetailResult()
    } catch (e: CancellationException) {
        // CancellationException ES una RuntimeException — un catch(Exception) desnudo
        // se la traga. Repropagar SIEMPRE antes de cualquier catch genérico.
        throw e
    } catch (e: IOException) {
        // NO envolver: classifyTablesSyncFailure() necesita la IOException intacta
        // para clasificarla como Retryable (mismo patrón que FastPaymentRecorder/OrderPaymentRecorder).
        Timber.w(e, "⚠️ [Tables] Sin red en addItems (venue=%s, order=%s) — se encolará", venueId, orderId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en addItems (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    }

    private fun Response<OrderDetailResponse>.toOrderDetailResult(): Result<OrderDetail> {
        val data = body()?.data
        return if (isSuccessful && data != null) {
            // hz:14c40593:D5: por aquí pasa toda lectura con la que se cobra (ver [SaldoDeMesaSinRed.pendienteDeSubir]).
            data.separadaDe?.newLocalOrderId?.let { syncOutbox.reloj.nacioCon(data.id, it) }
            // hz:9a3fa1e1:D4: el SERVIDOR los manda del más nuevo al más viejo y la ronda salía al revés de como se tecleó. Se acomodan en
            // su misma lista: la respuesta de «Enviar ronda» no trae todos los campos, y `copy` truena con lo que Gson dejó en null.
            (data.items as? MutableList)?.sortBy { it.createdAt.orEmpty() }
            Result.success(data)
        } else {
            val cuerpo = errorBody()?.string()
            Result.failure(
                BackendHttpException(
                    statusCode = code(),
                    message = parseBackendErrorMessage(cuerpo, message()),
                    errorCode = parseBackendErrorCode(cuerpo),
                ),
            )
        }
    }

    /**
     * Optimista: SOLO la ronda que se acaba de intentar mandar, con
     * `id`/`unitPrice`/`total` vacíos — Task 5/7 (que sí tienen el cheque
     * completo en memoria) son quienes fusionan esto contra el estado real.
     * Nunca se persiste ni se muestra tal cual: es la señal mínima de
     * "esto ya se aceptó localmente, sigue trabajando".
     */
    private fun optimisticAddItemsResult(orderId: String, items: List<AddOrderItemRequest>): OrderDetail =
        OrderDetail(
            id = orderId,
            items = items.mapIndexed { index, item ->
                OrderDetailItem(
                    id = "$OPTIMISTIC_ITEM_ID_PREFIX$index",
                    productId = item.productId,
                    quantity = item.quantity,
                    notes = item.notes,
                    weightQuantity = item.weightQuantity,
                )
            },
        )

    /**
     * "Cobro en efectivo" — Plan C, Task 8. A diferencia de [addItems], NO hay
     * una ruta online dedicada bajo `/tpv` para registrar un pago en efectivo
     * de Mesas (la única ruta genérica de pago, `POST
     * tpv/venues/{venueId}/orders/{orderId}`, es territorio de "Cobrar" —
     * intocable por regla dura del founder). En vez de eso, `PAY_CASH` viaja
     * SIEMPRE como intent — online u offline, el mecanismo es el MISMO:
     *
     * 1. [SyncOutbox.enqueue] escribe el intent (write-ahead, mismo patrón que
     *    [addItems]) — su `id` ES el `idempotencyKey` que el server usa tal
     *    cual (`applyPayCash` → `payCashOrder({ idempotencyKey: intent.id })`
     *    en `sync.mobile.service.ts`). Sin este id, un reintento de red
     *    cobraría dos veces — regla dura de
     *    `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.5.
     * 2. [SyncOutbox.replayNow] intenta reproducir el outbox COMPLETO del
     *    venue de inmediato (respeta el FIFO — si hay intents más viejos
     *    pendientes, este PAY_CASH espera su turno, igual que le tocaría
     *    esperar offline). Si hay red, el ack de ESTE intent llega en la misma
     *    llamada. Si no hay red (o el server cortó el batch en un RETRY
     *    anterior), `replayNow` regresa sin lanzar y sin ack — el intent queda
     *    PENDING, se drena solo después.
     *
     * Nunca se llama [classifyTablesSyncFailure] aquí — `replayNow` ya absorbe
     * la distinción red-caída-vs-servidor-respondió (nunca lanza salvo
     * `CancellationException`) y el ack mismo (ACKED/REJECTED/RETRY) es la
     * única fuente de verdad de negocio, aplicada por [SyncOutbox.applyAck].
     *
     * @param amount PESOS (major units) — la conversión a centavos ocurre
     *   SOLO en el payload de este intent, porque el contrato del reducer
     *   (`applyPayCash`) exige `amountCents`/`tipCents` enteros — ver
     *   `avoqado-server/.claude/rules/critical-warnings.md` ("* 100 SOLO en un
     *   boundary externo, luego inmediatamente de vuelta a pesos"). El
     *   dominio (`OrderDetail`, `TableSession`, este ViewModel) sigue en
     *   `BigDecimal` pesos en todo lo demás.
     */
    suspend fun payCash(
        venueId: String,
        orderId: String,
        isProvisional: Boolean,
        amount: BigDecimal,
        tip: BigDecimal = BigDecimal.ZERO,
        /**
         * D86: lo que la terminal creía que debía la cuenta ANTES de este cobro (pesos). La mesa abierta sin red no lo manda (como
         * ANDROID); una cuenta del SERVIDOR sí, y desde hz:14c40593:D5 también la nueva de una separación, aunque no haya subido. El SERVIDOR
         * lo usa sólo como rastro (`COBRO_SIN_RED_CON_DIFERENCIA` si su saldo es otro); nunca cambia ni rechaza el cobro, y uno viejo lo ignora.
         */
        saldoEsperado: SaldoVisto? = null,
    ): Result<PayCashOutcome> {
        val intentId = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            if (isProvisional) addProperty("localOrderId", orderId) else addProperty("orderId", orderId)
            addProperty("amountCents", amount.toCents())
            addProperty("tipCents", tip.toCents())
            addProperty("method", "CASH")
            if (saldoEsperado != null && saldoEsperado.saldo >= BigDecimal.ZERO) {
                addProperty("expectedBalanceBeforeCents", saldoEsperado.saldo.toCents())
                saldoEsperado.version?.let { addProperty("versionVista", it) }
            }
        }
        // D19: si ni siquiera se pudo escribir (la caja cerrada, el permiso, el disco), nada se cobró: se dice con su texto en
        // vez de dejar salir la excepción (que cerraba la pantalla). Una cancelación sigue saliendo: la fila pudo quedar escrita y
        // el próximo replay la manda sola.
        try {
            syncOutbox.enqueue(venueId, SyncIntentTypes.PAY_CASH, payload, id = intentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] No se pudo guardar el cobro en efectivo (venue=%s, order=%s)", venueId, orderId)
            return Result.failure(PayCashNoGuardadoException(e.message?.takeIf { it.isNotBlank() } ?: COBRO_NO_GUARDADO))
        }

        // D19 (`na78d478`): el desenlace de ESTE cobro lo decide la cola bajo su candado: el acuse de la pasada propia o, si otro
        // reproductor (el plano, la mesa, el trabajador) ya lo mandó, lo que dejó en su fila. Antes, sin acuse propio, salía
        // «guardado» aunque el SERVIDOR lo hubiera rechazado (PAX, 18-nov: «Cobro guardado · Cobrado $203», 0 pagos).
        // H48 (PAX, 23-dic): con el SERVIDOR colgado eran ~30 s de «Guardando…»; ahora a lo más [SyncOutbox.ESPERA_DE_LA_COLA_MS]. El envío que
        // se corta pudo cobrarse: el que lo repite lleva la misma llave y el SERVIDOR contesta con ese mismo pago.
        return when (val desenlace = syncOutbox.resolverSinEsperarDeMas(venueId, intentId)) {
            is SyncOutbox.DesenlaceDelIntent.Aceptado -> {
                val result = desenlace.result
                Result.success(
                    PayCashOutcome(
                        paymentId = result?.stringOrNull("paymentId"),
                        orderNumber = result?.stringOrNull("orderNumber"),
                        queued = false,
                        intentId = intentId,
                        // 🧾 `applyPayCash` (sync.mobile.service.ts) YA regresa
                        // `digitalReceipt: { accessKey, receiptUrl, autofacturaAvailable }`
                        // en el ack — el mismo shape que usan avoqado-android/ios. Antes de
                        // este cambio el cliente TPV lo descartaba por completo (solo leía
                        // paymentId/orderNumber), así que un cobro en EFECTIVO de Mesas
                        // nunca tenía forma de mostrar/compartir su recibo digital ni el
                        // acceso a autofactura — el hueco que este cambio cierra.
                        receiptUrl = result?.jsonObjectOrNull("digitalReceipt")?.stringOrNull("receiptUrl"),
                        autofacturaAvailable = result?.jsonObjectOrNull("digitalReceipt")?.booleanOrNull("autofacturaAvailable") ?: false,
                    ),
                )
            }
            // El acuse repetido del SERVIDOR (`ackFromExisting`) no trae `message`: se dice con el código (Codex r1 #7).
            is SyncOutbox.DesenlaceDelIntent.Rechazado -> Result.failure(
                PayCashRejectedException(
                    desenlace.message?.takeIf { it.isNotBlank() } ?: rechazoSinMotivo(desenlace.errorCode),
                    desenlace.errorCode,
                ),
            )
            // Sin red, o un intent anterior cortó en RETRY: sigue PENDING, se verá como "guardado" — NUNCA como error (regla de oro
            // offline). Un RETRY propio tampoco es la última palabra.
            SyncOutbox.DesenlaceDelIntent.EnEspera ->
                Result.success(PayCashOutcome(paymentId = null, orderNumber = null, queued = true, intentId = intentId))
            is SyncOutbox.DesenlaceDelIntent.NoSeSabe -> {
                Timber.e("❌ [Tables] Cobro en efectivo %s sin desenlace conocido: %s", intentId, desenlace.motivo)
                Result.failure(PayCashSinConfirmarException())
            }
        }
    }

    /**
     * "Liberar mesa" — Plan C, Task 8. Mismo patrón idempotente-online-u-offline
     * que [openTable]: `tableController.clearTable` es idempotente (liberar una
     * mesa ya libre es un no-op), así que no necesita write-ahead — un
     * DROP_RESPONSE que reintente offline sobre la MISMA mesa nunca duplica
     * nada. El server RECHAZA la liberación si queda una cuenta sin pagar
     * (`applyClearTable`/`table.tpv.service.ts::clearTable`) — ese rechazo se
     * propaga tal cual, nunca se disfraza de éxito.
     *
     * D79 (como el D75 de ANDROID): el intent sin red nombra la cuenta que esta terminal soltó —[orderId] con
     * [isProvisional] decide `localOrderId` u `orderId`, igual que [payCash]—. Si la mesa se abrió sin red y mientras
     * tanto recibió otra cuenta, el SERVIDOR deja la cuenta de esta terminal aparte (D51/D71); con la cuenta en el
     * payload contesta ACK sin tocar la mesa cuando la suya ya no debe y la mesa debe otra, en vez de rechazar y dejar
     * una «operación por revisar» que nadie puede resolver. Sin [orderId] (o con un SERVIDOR viejo) todo queda como antes.
     * La ruta en línea no cambia: no acepta cuenta y su rechazo no deja nada por revisar.
     *
     * H48: si el efectivo de [orderId] todavía no sube, va detrás de él: en línea le ganaría y el SERVIDOR diría que la cuenta debe.
     */
    suspend fun clearTable(
        venueId: String,
        tableId: String,
        orderId: String? = null,
        isProvisional: Boolean = false,
    ): Result<Unit> {
        if (orderId != null && conEfectivoPorSubir(venueId, orderId)) {
            syncOutbox.enqueue(venueId, SyncIntentTypes.CLEAR_TABLE, clearTablePayload(tableId, orderId, isProvisional))
            return Result.success(Unit)
        }
        val onlineResult = try {
            val response = api.clearTable(venueId, tableId)
            if (response.isSuccessful) {
                Result.success(Unit)
            } else {
                Result.failure(
                    BackendHttpException(
                        statusCode = response.code(),
                        message = parseBackendErrorMessage(response.errorBody()?.string(), response.message()),
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en clearTable (venue=%s, table=%s) — se liberará offline", venueId, tableId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en clearTable (venue=%s, table=%s)", venueId, tableId)
            Result.failure(e)
        }

        onlineResult.onSuccess { return Result.success(Unit) }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                val payload = clearTablePayload(tableId, orderId, isProvisional)
                syncOutbox.enqueue(venueId, SyncIntentTypes.CLEAR_TABLE, payload)
                Timber.i("📤 [Tables] Sin conexión — CLEAR_TABLE encolado (venue=%s, table=%s)", venueId, tableId)
                Result.success(Unit)
            }

            else -> onlineResult
        }
    }

    /** Si no se puede leer, no: se intenta en línea, como siempre. */
    private suspend fun conEfectivoPorSubir(venueId: String, orderId: String): Boolean = try {
        syncOutbox.vivasQueMencionan(venueId, orderId).any { it.type == SyncIntentTypes.PAY_CASH && it.status == SyncIntentEntity.STATUS_PENDING }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo revisar si hay un efectivo por subir de %s", orderId)
        false
    }

    /** D79: `tableId` y, si se conoce, la cuenta que se soltó (`localOrderId` mientras la sesión siga provisional). */
    internal fun clearTablePayload(tableId: String, orderId: String?, isProvisional: Boolean): JsonObject =
        JsonObject().apply {
            addProperty("tableId", tableId)
            if (!orderId.isNullOrBlank()) {
                if (isProvisional) addProperty("localOrderId", orderId) else addProperty("orderId", orderId)
            }
        }

    // ══════════════════════════════════════════════════════════════════
    // Fase 1 (2026-08-03) — SPLIT_ORDER · APPLY_DISCOUNT · COMP_ORDER · MOVE_ORDER
    // Los 4 intents que la auditoría de completitud encontró sin UI. Ver
    // `.superpowers/sdd/2026-07-24-tpv-plan-c-modulo-mesas/completeness-audit.md`.
    // ══════════════════════════════════════════════════════════════════

    /**
     * hz:14c40593:D5: «Separar cuenta», siempre por la cola como [payCash]: se guarda en la terminal ANTES de tocar la red, con la llave de
     * la cuenta nueva puesta aquí, así que ni una respuesta perdida ni un segundo envío la separan dos veces. El MESERO espera a lo más
     * [SyncOutbox.ESPERA_DE_LA_COLA_MS]; sin respuesta, la cuenta nueva nace provisional y ya se puede trabajar y cobrar.
     *
     * [mesa] = «Mesa 4», para los textos. [cuenta] = TODA la cuenta como está antes de separarla: la foto se queda en la terminal, y de ella
     * salen la hoja y los importes mientras no haya internet. [elegidos] = los ids que se van.
     *
     * Falla con [CuentaNoSeparadaException] (no se separó: la hoja sigue abierta y enseña el texto) o con [SeparacionSinConfirmarException]
     * (no se sabe: se cierra la hoja y no se abre ninguna cuenta).
     */
    suspend fun separarCuenta(
        venueId: String,
        orderId: String,
        tableId: String,
        mesa: String,
        cuenta: CuentaParaSeparar,
        elegidos: Set<String>,
    ): Result<TableOpenOutcome> {
        val (seVan, seQuedan) = cuenta.renglones.partition { it.id in elegidos }
        // Uno elegido que ya no está en la cuenta tampoco pasa: se separa todo lo elegido o nada.
        if (seVan.isEmpty() || seQuedan.isEmpty() || seVan.size != elegidos.size) {
            return Result.failure(CuentaNoSeparadaException("Elige al menos un producto y deja al menos uno en la cuenta original."))
        }
        val intentId = UUID.randomUUID().toString()
        val nueva = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            addProperty("orderId", orderId)
            add("itemRefs", gson.toJsonTree(seVan.map { it.id }))
            addProperty("newLocalOrderId", nueva)
            // Si la terminal está cobrando esta cuenta, el SERVIDOR la rechaza de una vez en lugar de pedir que espere: en espera se podría
            // cobrar la nueva mientras la original se paga completa con tarjeta. Guarda ese «no» con la llave: lo que llegue tarde recibe el mismo.
            addProperty("rechazarSiCobraLaTerminal", true)
            addProperty("sinAjustes", cuenta.sinAjustes)
            // Los dos o ninguno: sin ellos la cuenta se separa igual, pero las dos esperan a la conexión para cobrarse.
            val van = seVan.mapNotNull { it.parteCents }
            val quedan = seQuedan.mapNotNull { it.parteCents }
            if (cuenta.cobrable && van.size + quedan.size == cuenta.renglones.size) {
                addProperty("importeCents", van.sum())
                addProperty("restoCents", quedan.sum())
            }
            add("renglones", gson.toJsonTree(cuenta.renglones))
            cuenta.version?.let { addProperty("versionLeida", it) }
            addProperty("tableId", tableId)
            addProperty(SyncOutbox.DESCRIPCION_LOCAL, "$mesa · " + seVan.joinToString { "${it.cantidad}× ${it.nombre}" })
        }
        try {
            // Una separación de esos mismos productos que sigue en la cola es la que no se pudo confirmar: otra fila los separaría dos veces.
            if (yaSeEstanSeparando(venueId, orderId, elegidos)) return Result.failure(SeparacionSinConfirmarException(mesa))
            syncOutbox.enqueue(venueId, SyncIntentTypes.SPLIT_ORDER, payload, id = intentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] No se pudo guardar la separación (venue=%s, order=%s)", venueId, orderId)
            return Result.failure(CuentaNoSeparadaException(SEPARACION_NO_GUARDADA))
        }
        return resolverSeparacion(venueId, intentId, nueva, mesa)
    }

    /** ¿Alguna separación de [orderId] que sigue en la cola, y que nadie ha deshecho, se lleva uno de [elegidos]? */
    private suspend fun yaSeEstanSeparando(venueId: String, orderId: String, elegidos: Set<String>): Boolean {
        val enLaCola = separacionesPorSubir(orderId, syncOutbox.vivasQueMencionan(venueId, orderId)).map { (_, datos) -> datos }
        val deshechas = enLaCola.mapNotNull { it.texto("sourceLocalOrderId") }
        return enLaCola.any { datos ->
            datos.texto("newLocalOrderId")?.let { it !in deshechas } == true && datos.getAsJsonArray("itemRefs").any { it.asString in elegidos }
        }
    }

    /**
     * hz:14c40593:D5: qué pasó con la separación [intentId] que ya está en la cola ([nueva] = la llave de la cuenta nueva), con el MESERO
     * esperando a lo más [SyncOutbox.ESPERA_DE_LA_COLA_MS]. La usa [separarCuenta] y sirve igual para releer una cuenta nueva que sigue
     * provisional antes de cobrarla.
     */
    suspend fun resolverSeparacion(venueId: String, intentId: String, nueva: String, mesa: String): Result<TableOpenOutcome> =
        when (val desenlace = syncOutbox.resolverSinEsperarDeMas(venueId, intentId)) {
            is SyncOutbox.DesenlaceDelIntent.Aceptado -> {
                val creada = desenlace.result?.stringOrNull("createdOrderId")
                if (creada == null) {
                    Timber.e("❌ [Tables] Separación %s aceptada sin decir qué cuenta nació", intentId)
                    Result.failure(SeparacionSinConfirmarException(mesa))
                } else {
                    Result.success(
                        TableOpenOutcome(
                            orderId = creada,
                            orderNumber = desenlace.result?.stringOrNull("createdOrderNumber"),
                            version = desenlace.result?.intOrNull("createdVersion") ?: 1,
                            isProvisional = false,
                        ),
                    )
                }
            }
            SyncOutbox.DesenlaceDelIntent.EnEspera ->
                Result.success(TableOpenOutcome(orderId = nueva, orderNumber = null, version = 1, isProvisional = true))
            is SyncOutbox.DesenlaceDelIntent.Rechazado -> {
                quitarDeRechazadas(venueId, intentId)
                val motivo = desenlace.message?.takeIf { it.isNotBlank() }
                    ?: ("El sistema no aceptó separar la cuenta" + desenlace.errorCode?.let { " ($it)" }.orEmpty() + ".")
                Result.failure(CuentaNoSeparadaException(motivo))
            }
            is SyncOutbox.DesenlaceDelIntent.NoSeSabe -> {
                Timber.e("❌ [Tables] Separación %s sin desenlace conocido: %s", intentId, desenlace.motivo)
                Result.failure(SeparacionSinConfirmarException(mesa))
            }
        }

    /** El MESERO ya leyó por qué no: en «Acciones rechazadas» no hay nada que resolver. */
    private suspend fun quitarDeRechazadas(venueId: String, intentId: String) {
        try {
            syncOutbox.dismissRejected(venueId, intentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Tables] El rechazo %s se queda en «Acciones rechazadas»", intentId)
        }
    }

    /**
     * hz:14c40593:D5: ¿la cola trae una separación de la cuenta [orderId], o un «Deshacer» suyo, que todavía no sube? Entonces nada de esa
     * cuenta se le adelanta, aunque haya red: la separación se decidió con la cuenta de ese momento. Si la cola no se puede leer, sí.
     */
    suspend fun esperaSuSeparacion(venueId: String, orderId: String): Boolean = try {
        separacionesPorSubir(orderId, syncOutbox.vivasQueMencionan(venueId, orderId)).isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] No se pudo leer la cola: lo de esta cuenta va detrás de ella (venue=%s, order=%s)", venueId, orderId)
        true
    }

    /** Las filas de [tipo] de la cuenta que siguen en la cola, en orden: su id y sus datos. */
    private suspend fun deLaCuenta(venueId: String, orderId: String, localOrderId: String?, tipo: String): List<Pair<String, JsonObject>> {
        val ids = listOfNotNull(orderId, localOrderId)
        return ids.flatMap { syncOutbox.vivasQueMencionan(venueId, it) }.distinctBy { it.id }
            .filter { it.type == tipo && it.status == SyncIntentEntity.STATUS_PENDING }
            .map { it.id to gson.fromJson(it.payloadJson, JsonObject::class.java) }
            .filter { (_, datos) -> (datos.texto("orderId") ?: datos.texto("localOrderId")) in ids }
    }

    private fun JsonObject.lista(campo: String): List<String>? = getAsJsonArray(campo)?.map { it.asString }

    /**
     * hz:nube0000:na12cf2a: `baseItemIds`, lo que la CAJERA veía al regalar la cuenta: [deLaPantalla] (ids del SERVIDOR) y los renglones de sus rondas
     * que siguen en la cola, con su llave. Al subir, el SERVIDOR regala ésos y cobra lo que otra caja agregó mientras tanto. Vacía también
     * viaja: no se veía nada, no se regala nada.
     *
     * Con una separación de esta cuenta sin subir se veía lo que quedó en ella: con lo que se fue, el SERVIDOR lo hallaría en la otra cuenta y
     * rechazaría la cortesía entera.
     *
     * No viaja, y entonces regala todo lo que haya, si no se sabe qué se veía o con más de lo que el SERVIDOR acepta.
     */
    private suspend fun JsonObject.ponerLoVisto(venueId: String, orderId: String, localOrderId: String?, deLaPantalla: List<String>?) {
        val filas = syncOutbox.vivasQueMencionan(venueId, orderId)
        val vistos = if (separacionesPorSubir(orderId, filas).isEmpty()) deLaPantalla else {
            // También las que no procedieron: sin ellas la foto puede estar corta.
            val todas = (filas + syncOutbox.separacionesQueMencionan(venueId, orderId)).distinctBy { it.id }.sortedBy { it.seq }
            cuentaSeparadaDe(orderId, todas)?.renglones?.map { it.id }?.ifEmpty { null }
        }
        if (vistos == null) return
        val enLaCola = deLaCuenta(venueId, orderId, localOrderId, SyncIntentTypes.ADD_ITEMS)
            .flatMap { (ronda, datos) ->
                // La de una mesa abierta sin internet se guarda sin llave: el SERVIDOR le pone ésta al recibirla.
                (datos.getAsJsonArray("items") ?: JsonArray()).mapIndexed { n, renglon -> renglon.asJsonObject.texto("externalId") ?: "sync:$ronda:$n" }
            }
        val lista = (vistos.filterNot { it.startsWith(OPTIMISTIC_ITEM_ID_PREFIX) } + enLaCola).distinct()
        if (lista.size <= TOPE_DE_LO_VISTO) add("baseItemIds", gson.toJsonTree(lista))
    }

    /** Lo que se manda detrás de su separación cae en la misma rama que «sin red»: se encola y sube en orden (ver [esperaSuSeparacion]). */
    private fun detrasDeSuSeparacion(): Result<Nothing> = Result.failure(IOException("detrás de la separación que esta terminal tiene sin subir"))

    /**
     * "Descuentos disponibles" — `GET tpv/venues/{venueId}/orders/{orderId}/discounts/available`.
     * Lectura pura, mismo criterio que [getTables]: nunca se encola. Solo
     * alcanzable con el cheque cargado (no provisional) — ver
     * [com.jaac.avoqado_tpv.features.tables.presentation.DiscountPickerSheet].
     */
    suspend fun getAvailableDiscounts(venueId: String, orderId: String): Result<List<AvailableDiscount>> = try {
        val response = api.getAvailableDiscounts(venueId, orderId)
        val data = response.body()?.data
        if (response.isSuccessful && data != null) {
            Result.success(
                data.map {
                    AvailableDiscount(
                        id = it.id,
                        name = it.name,
                        type = it.type,
                        value = it.value,
                        requiresApproval = it.requiresApproval,
                        estimatedSavings = it.estimatedSavings,
                        // D51: el SERVIDOR dice qué permiso le falta a quien pregunta; se pinta con el texto de ese rechazo (403).
                        bloqueadaPor = it.missingPermission?.let { p -> textoDePermiso(p, "Lo aplica alguien con otro permiso") },
                        // D2: sin ámbito (SERVIDOR viejo) cuenta como de cuenta, como antes.
                        deCuenta = it.scope == null || it.scope == "ORDER",
                    )
                },
            )
        } else {
            Result.failure(
                BackendHttpException(statusCode = response.code(), message = parseBackendErrorMessage(response.errorBody()?.string(), response.message())),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getAvailableDiscounts (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getAvailableDiscounts (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    }

    /**
     * "Aplicar descuento" — `POST tpv/venues/{venueId}/orders/{orderId}/discounts/apply`.
     * Aditivo y reversible desde el dashboard — no requiere confirmación de
     * dos pasos (los números exactos ya se muestran en
     * [com.jaac.avoqado_tpv.features.tables.presentation.DiscountPickerSheet]
     * antes de tocar la fila, que ya funciona como el "preview" — la regla de
     * doble-confirmación es del MCP, no de la TPV, pero el espíritu — nunca
     * aplicar dinero a ciegas — se respeta igual).
     *
     * `requiresApproval=true` — sin flujo de autorización de gerente en esta
     * versión de la TPV, la fila se deshabilita en la UI con la razón visible
     * (ver KDoc de `AvailableDiscountDto`); este método nunca se llama para
     * esos ids desde la UI actual, pero no los rechaza aquí tampoco — es una
     * decisión de presentación, no de esta capa.
     *
     * D2 (hz:2a215c44:D2): sólo un descuento de TODA la cuenta se APLICA desde la cola. De otro ámbito, el reenvío del
     * SERVIDOR (`APPLY_DISCOUNT` → `applyOrderDiscountInTransaction`) sólo contesta «ya está» si al procesarlo la cuenta ya lo
     * trae, y si no lo rechaza: antes la pantalla decía «guardado» y terminaba en «Acciones rechazadas». Uno de producto, categoría,
     * grupo o 2x1 que falla por red se sigue encolando (su fila frena el cobro de la mesa hasta que se resuelve, Codex r2 #1;
     * si al reenviarlo la cuenta no lo trae, su rechazo queda en «Acciones rechazadas», Codex r9 #1) y sale con
     * [ScopedDiscountRequiresConnectionException]; un rechazo del SERVIDOR sigue igual.
     */
    suspend fun applyDiscount(
        venueId: String,
        orderId: String,
        discountId: String,
        /** D2 (hz:2a215c44:D2): false = de producto, categoría, grupo de clientes o 2x1: sin red no se da por guardado. */
        deCuenta: Boolean = true,
        /** Lo que la CAJERA veía al tocar, sin lo que sigue en la cola: ver [ponerLoVisto]. */
        vistos: List<String>? = null,
        /** La llave con que esta terminal abrió la cuenta sin internet, si fue ella: sus rondas pueden seguir en la cola con ese id. */
        localOrderId: String? = null,
    ): Result<DiscountOutcome> {
        val detras = esperaSuSeparacion(venueId, orderId)
        // Uno con ámbito no lo aplica la cola, y aquí no hay duda de si entró: no salió. Sin fila que frene el cobro.
        if (detras && !deCuenta) {
            return Result.failure(ScopedDiscountRequiresConnectionException(CAMBIO_POR_SINCRONIZAR))
        }
        // hz:nube0000:na12cf2a, un gesto, una llave: si ese descuento ya espera en la cola de esta cuenta, otro toque no crea otro. Sin poder
        // leer la cola no se manda: podría ser el segundo.
        val conLoVisto = JsonObject()
        val yaEspera = try {
            if (deCuenta) conLoVisto.ponerLoVisto(venueId, orderId, localOrderId, vistos)
            deLaCuenta(venueId, orderId, null, SyncIntentTypes.APPLY_DISCOUNT).any { (_, datos) -> datos.texto("discountId") == discountId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] No se pudo leer la cola: el descuento no sale (venue=%s, order=%s)", venueId, orderId)
            return Result.failure(e)
        }
        if (yaEspera) {
            return if (deCuenta) Result.success(DiscountOutcome(queued = true, amount = null, newOrderTotal = null)) else Result.failure(ScopedDiscountRequiresConnectionException())
        }
        // La misma llave en el POST y en la cola, como [applyServiceCharge]: si el POST entró y se perdió la respuesta, el SERVIDOR contesta el
        // reenvío con su recibo. No revive lo que un gerente quitó ni regala lo que llegó después.
        val toque = UUID.randomUUID().toString()
        val llave = syncOutbox.identidadUuid?.let { HttpOperationToken(id = toque, deviceId = it) }
        val onlineResult = if (detras) detrasDeSuSeparacion() else try {
            api.applyDiscount(venueId, orderId, ApplyDiscountRequest(discountId = discountId, httpOperation = llave))
                .toApplyDiscountResult(conTextoDePermiso = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en applyDiscount (venue=%s, order=%s) — se encolará", venueId, orderId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en applyDiscount (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        }

        onlineResult.onSuccess { result ->
            return Result.success(DiscountOutcome(queued = false, amount = result.amount, newOrderTotal = result.newOrderTotal))
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                val payload = conLoVisto.apply {
                    addProperty("orderId", orderId)
                    addProperty("discountId", discountId)
                }
                syncOutbox.enqueue(venueId, SyncIntentTypes.APPLY_DISCOUNT, payload, id = toque)
                if (!deCuenta) {
                    Timber.i("📤 [Tables] Sin conexión — descuento con ámbito encolado: sólo se acepta si la cuenta ya lo trae (venue=%s, order=%s)", venueId, orderId)
                    return Result.failure(ScopedDiscountRequiresConnectionException())
                }
                Timber.i("📤 [Tables] Sin conexión — APPLY_DISCOUNT encolado (venue=%s, order=%s)", venueId, orderId)
                Result.success(DiscountOutcome(queued = true, amount = null, newOrderTotal = null))
            }

            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("applyDiscount sin causa"))
        }
    }

    /**
     * "Quitar descuento aplicado" — `DELETE
     * tpv/venues/{venueId}/orders/{orderId}/discounts/{discountId}`. SIEMPRE
     * online — paridad Android 2026-08-06 (`paridad-android-tpv.md`,
     * Hallazgo #4): el contrato de 14 intents
     * (`avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.1) solo
     * incluye `APPLY_DISCOUNT`, nunca "quitar" — Android's
     * `TableOrderViewModel.removeDiscount` confirma la misma asimetría
     * (`requireOnline("quitar un descuento aplicado")`, sin equivalente
     * offline). Un fallo de red NUNCA se encola — mismo patrón ya establecido
     * en este archivo para cortesía de artículo puntual
     * ([ItemCompRequiresConnectionException]): se propaga como
     * [RemoveDiscountRequiresConnectionException] para que la UI lo
     * distinga de un rechazo de negocio real (orden pagada, descuento ya
     * removido por otro dispositivo, etc.) — nunca un error genérico.
     *
     * El equivalente "quitar cargo por servicio" (`DELETE
     * .../service-charges/{id}`) YA existe bajo `/tpv` desde el commit
     * `a0470a74` de `avoqado-server` — ver [removeServiceCharge] abajo, mismo
     * patrón exacto.
     */
    suspend fun removeDiscount(venueId: String, orderId: String, discountId: String): Result<DiscountOutcome> {
        if (esperaSuSeparacion(venueId, orderId)) return Result.failure(RemoveDiscountRequiresConnectionException(CAMBIO_POR_SINCRONIZAR))
        val onlineResult = try {
            api.removeDiscount(venueId, orderId, discountId).toApplyDiscountResult()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en removeDiscount (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en removeDiscount (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        }

        onlineResult.onSuccess { result ->
            return Result.success(DiscountOutcome(queued = false, amount = result.amount, newOrderTotal = result.newOrderTotal))
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> Result.failure(RemoveDiscountRequiresConnectionException())
            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("removeDiscount sin causa"))
        }
    }

    /**
     * hz:3f9045b4:D3: el cupón que el MESERO teclea. SÓLO en línea, como [removeDiscount], y NUNCA se encola: el SERVIDOR lo valida y
     * aparta su uso. Sin respuesta no se sabe si entró; teclearlo otra vez no lo pone dos veces («ya está en la cuenta»).
     */
    suspend fun applyCoupon(venueId: String, orderId: String, codigo: String): Result<DiscountOutcome> {
        if (esperaSuSeparacion(venueId, orderId)) return Result.failure(CuponSinConfirmarException(CAMBIO_POR_SINCRONIZAR))
        val onlineResult = try {
            api.applyCoupon(venueId, orderId, ApplyTableCouponRequest(codigo)).toApplyDiscountResult(conTextoDePermiso = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin respuesta en applyCoupon (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en applyCoupon (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        }

        onlineResult.onSuccess { result ->
            return Result.success(DiscountOutcome(queued = false, amount = result.amount, newOrderTotal = result.newOrderTotal))
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> Result.failure(CuponSinConfirmarException())
            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("applyCoupon sin causa"))
        }
    }

    private fun Response<com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyDiscountResponse>.toApplyDiscountResult(conTextoDePermiso: Boolean = false):
        Result<com.jaac.avoqado_tpv.features.tables.data.api.dto.DiscountApplyResult> {
        val body = body()
        val data = body?.data
        return if (isSuccessful && body?.success == true && data != null) {
            Result.success(data)
        } else {
            val raw = errorBody()?.string()
            val texto = body?.error ?: parseBackendErrorMessage(raw, message())
            Result.failure(
                BackendHttpException(
                    statusCode = code(),
                    message = if (conTextoDePermiso) permisoRequeridoDe(code(), raw, texto)?.message ?: texto else texto,
                ),
            )
        }
    }

    /**
     * "Dar de cortesía" — `POST tpv/venues/{venueId}/orders/{orderId}/comp`.
     *
     * 🔴 La asimetría que manda aquí (regla dura,
     * `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §5): cortesía
     * de TODA la cuenta ([itemIds] vacío) tiene equivalente offline (intent
     * `COMP_ORDER`, delega en `compWholeOrder` — ver
     * `sync.mobile.service.ts`); cortesía de artículo(s) puntual(es) YA
     * enviados ([itemIds] no vacío) es SIEMPRE online — el reducer de replay
     * NUNCA lee `itemIds`, así que encolarla aplicaría cortesía a la cuenta
     * ENTERA cuando por fin reproduzca, no solo a los artículos elegidos. Por
     * eso la rama con [itemIds] nunca llama [SyncOutbox.enqueue] pase lo que
     * pase — un fallo transitorio se propaga con un mensaje claro en vez de
     * disfrazarse de "guardado offline".
     */
    suspend fun compOrder(
        venueId: String,
        orderId: String,
        itemIds: List<String>,
        reason: String,
        staffId: String,
        overrideToken: String? = null,
        /** Ver [applyDiscount]. */
        vistos: List<String>? = null,
        localOrderId: String? = null,
    ): Result<CompOutcome> {
        val detras = esperaSuSeparacion(venueId, orderId)
        // La cola sólo sabe regalar la cuenta entera, y sin el permiso del gerente: lo demás pide conexión y el permiso no se gasta.
        if (detras && (itemIds.isNotEmpty() || overrideToken != null)) return Result.failure(ItemCompRequiresConnectionException(CAMBIO_POR_SINCRONIZAR))
        val conLoVisto = JsonObject().apply { if (itemIds.isEmpty() && overrideToken == null) ponerLoVisto(venueId, orderId, localOrderId, vistos) }
        // Un gesto, una llave: si la que espera ya regala todo lo que se ve, otra saldría «por revisar». Con una ronda nueva sí va otra: la cubre.
        val queSeVe = conLoVisto.lista("baseItemIds")
        if (itemIds.isEmpty() && overrideToken == null && deLaCuenta(venueId, orderId, null, SyncIntentTypes.COMP_ORDER).any { (_, datos) ->
                val cubre = datos.lista("baseItemIds")
                cubre == null || (queSeVe != null && cubre.containsAll(queSeVe))
            }
        ) {
            return Result.success(CompOutcome(queued = true, total = null, version = null))
        }
        // hz:552def0b:D1: la misma llave en el POST y en la cola, como [applyDiscount]: si el POST entró y se perdió la respuesta, el reenvío no
        // vuelve a dar la cortesía que un gerente quitó. Sólo la que puede ir a la cola: un producto suelto o con PIN no lleva.
        val toque = UUID.randomUUID().toString()
        val llave = if (itemIds.isEmpty() && overrideToken == null) syncOutbox.identidadUuid?.let { HttpOperationToken(id = toque, deviceId = it) } else null
        val onlineResult = if (detras) detrasDeSuSeparacion() else callCompOrder(venueId, orderId, CompOrderRequest(itemIds, reason, staffId, httpOperation = llave), overrideToken)
        onlineResult.onSuccess { result ->
            return Result.success(CompOutcome(queued = false, total = result.total, version = result.version))
        }

        // Con token ya se mandó la cortesía y no sabemos si pasó: nunca se encola (se duplicaría); el mesero revisa la cuenta.
        // Cualquier fallo (red, 500, 400...) salvo el 403 de permiso, que el ViewModel ya trata: el token pudo gastarse y la cortesía aplicarse.
        if (overrideToken != null && onlineResult.exceptionOrNull() !is com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException) {
            return Result.failure(NoConfirmadaException())
        }

        if (itemIds.isNotEmpty()) {
            val outcome = classifyTablesSyncFailure(onlineResult.exceptionOrNull())
            return Result.failure(
                if (outcome is TablesSyncOutcome.Retryable) {
                    ItemCompRequiresConnectionException()
                } else {
                    onlineResult.exceptionOrNull() ?: IllegalStateException("compOrder sin causa")
                },
            )
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                val payload = conLoVisto.apply {
                    addProperty("orderId", orderId)
                    addProperty("reason", reason)
                }
                syncOutbox.enqueue(venueId, SyncIntentTypes.COMP_ORDER, payload, id = toque)
                Timber.i("📤 [Tables] Sin conexión — COMP_ORDER (toda la cuenta) encolado (venue=%s, order=%s)", venueId, orderId)
                Result.success(CompOutcome(queued = true, total = null, version = null))
            }

            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("compOrder sin causa"))
        }
    }

    private suspend fun callCompOrder(
        venueId: String,
        orderId: String,
        cuerpo: CompOrderRequest,
        overrideToken: String?,
    ): Result<com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderResult> = try {
        val response = api.compOrder(venueId, orderId, cuerpo, overrideToken)
        val data = response.body()?.data
        if (response.isSuccessful && data != null) {
            Result.success(data)
        } else {
            val raw = response.errorBody()?.string()
            val texto = parseBackendErrorMessage(raw, response.message())
            Result.failure(
                permisoRequeridoDe(response.code(), raw, texto)
                    ?: BackendHttpException(statusCode = response.code(), message = texto),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en compOrder (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en compOrder (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    }

    /**
     * "Mover mesa" — Fase 1. Igual que [payCash], NO hay ruta online dedicada
     * bajo `/tpv` para mover una cuenta de mesa (`tableService.moveOrderToTable`
     * solo existe del lado del reducer de replay, verificado 2026-08-03 contra
     * `table.tpv.service.ts` — cero `router.post` con "move" en `tpv.routes.ts`).
     * `MOVE_ORDER` viaja SIEMPRE como intent — write-ahead + replay inmediato,
     * MISMO patrón que [payCash]: funciona online y offline con el mismo
     * código, y la idempotencia de `[venueId, idempotencyKey]` a nivel de
     * `sync/intents` (no solo la de `PAY_CASH`) hace que reproducir el mismo
     * intent nunca mueva la cuenta dos veces.
     */
    suspend fun moveOrder(venueId: String, orderId: String, isProvisional: Boolean, targetTableId: String): Result<MoveOutcome> {
        val intentId = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            if (isProvisional) addProperty("localOrderId", orderId) else addProperty("orderId", orderId)
            addProperty("targetTableId", targetTableId)
        }
        syncOutbox.enqueue(venueId, SyncIntentTypes.MOVE_ORDER, payload, id = intentId)

        val ack = acuseConTope(venueId, intentId)
        return when {
            ack == null -> Result.success(MoveOutcome(queued = true, targetTableId = targetTableId, version = null))
            ack.isAcked -> Result.success(MoveOutcome(queued = false, targetTableId = targetTableId, version = ack.result?.intOrNull("version")))
            ack.isRejected -> Result.failure(MoveOrderRejectedException(ack.message ?: "No se pudo mover la mesa", ack.errorCode))
            else -> Result.success(MoveOutcome(queued = true, targetTableId = targetTableId, version = null))
        }
    }

    /**
     * Sube la cola y devuelve el acuse de [intentId], esperando a lo más [SyncOutbox.ESPERA_DE_LA_COLA_MS]. Con el SERVIDOR colgado
     * (WiFi bien, nadie contesta) la espera duraba todo el plazo del envío, ~26 s con la hoja en gris (hz:cf2c4372:D6). La fila ya
     * se guardó antes y el SERVIDOR no aplica dos veces la misma llave: cortar la espera es seguro y la cola la vuelve a mandar.
     *
     * Sin acuse propio no siempre es «pendiente» (hz:ad478f92:D3, Codex r1 #4; hz:cf2c4372:D6, Codex r1 #1): el trabajador u otra
     * recarga pudo resolver la fila antes que este envío, o el tope cortó justo después. Se lee la fila: ACKED o REJECTED/DISMISSED
     * se dicen como tal; si sigue pendiente o no se puede leer, `null` = en la cola.
     */
    private suspend fun acuseConTope(venueId: String, intentId: String): SyncIntentAck? {
        var capturedAck: SyncIntentAck? = null
        withTimeoutOrNull(SyncOutbox.ESPERA_DE_LA_COLA_MS) {
            syncOutbox.replayNow(venueId) { intent, ack ->
                if (intent.id == intentId) capturedAck = ack
            }
        }
        capturedAck?.let { return it }
        val fila = try {
            syncOutbox.leer(venueId, intentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        return when (fila.status) {
            // Con su resultado guardado (la versión de la cuenta, Codex r2): sin él, «Cuenta movida» conservaba la versión vieja.
            SyncIntentEntity.STATUS_ACKED -> SyncIntentAck(
                id = intentId,
                status = "ACKED",
                result = fila.resultJson?.let { runCatching { com.google.gson.JsonParser.parseString(it).asJsonObject }.getOrNull() },
            )
            SyncIntentEntity.STATUS_REJECTED, SyncIntentEntity.STATUS_DISMISSED ->
                SyncIntentAck(id = intentId, status = "REJECTED", errorCode = fila.errorCode, message = fila.message)
            else -> null
        }
    }

    /** Rechazo de NEGOCIO de un `MOVE_ORDER` (ack `REJECTED`) — viaja dentro de un 200 de `sync/intents`, no es HTTP. */
    class MoveOrderRejectedException(message: String, val errorCode: String?) : Exception(message)

    // ══════════════════════════════════════════════════════════════════
    // Fase 2 (2026-08-03) — MERGE_ORDERS · CANCEL_ORDER · ASSIGN_ORDER
    // Las 3 acciones que quedaban de la auditoría de completitud original
    // (10 huecos; Fase 1 cerró 4). Ver `.superpowers/sdd/2026-07-24-tpv-plan-c-modulo-mesas/fase-2-report.md`.
    // ══════════════════════════════════════════════════════════════════

    /**
     * "Fusionar cuentas" — `POST tpv/venues/{venueId}/orders/{orderId}/merge`.
     * Body `{sourceOrderId}` — la cuenta de ESTA pantalla ([targetOrderId], el
     * DESTINO que sobrevive) absorbe [sourceOrderId] (el ORIGEN, elegido en
     * [com.jaac.avoqado_tpv.features.tables.presentation.MergeOrdersSheet] de
     * una mesa OCUPADA distinta) y el origen queda `CANCELLED`.
     *
     * Mismo criterio que [separarCuenta]: solo alcanzable con AMBAS cuentas
     * REALES — el target porque la sesión no puede ser provisional (mismo
     * gate que `hasSentItems`/`!session.isProvisional` en el overflow menu),
     * el source porque siempre viene de [com.jaac.avoqado_tpv.features.tables.presentation.TableOrderViewModel.loadMergeCandidateTables]
     * ([getTables], que solo lista cuentas que el server YA conoce — nunca un
     * UUID local). Por eso, a diferencia de [moveOrder]/[cancelOrder]/[assignOrder],
     * este método nunca necesita `isProvisional` ni `localOrderId`.
     *
     * hz:b7db38c8:D1, la misma llave: el POST lleva la llave del toque y, si
     * falla por red, la cola usa ESE id. Si la unión sí entró y se perdió la
     * respuesta, el SERVIDOR ve su recibo y el reenvío se confirma, sin volver
     * a unir y sin la falsa «operación por revisar» (igual que [applyServiceCharge]).
     *
     * El server también rechaza (permanente) si el origen tiene descuentos o
     * cargos por servicio MANUALES sin quitar primero, o si cualquiera de las
     * dos cuentas ya tiene un pago — esos mensajes se propagan tal cual, esta
     * función no los reinterpreta.
     */
    suspend fun mergeOrders(
        venueId: String,
        targetOrderId: String,
        sourceOrderId: String,
        detrasDeLaCola: Boolean = false,
        /** El PIN de un gerente vale UNA vez y no viaja en la cola: con él, o se juntan ahora o se dice que no. */
        overrideToken: String? = null,
        /**
         * hz:14c40593:D5: es «Deshacer separación» y ésta es la mesa («Mesa 4»). Con [detrasDeLaCola], el MESERO espera el desenlace como al
         * separar ([resolverSeparacion]), y un «no» le sale a él: no queda en «Acciones rechazadas».
         */
        deshacerEn: String? = null,
        /** hz:14c40593:D5: [sourceOrderId] es la llave que le puso esta terminal: el SERVIDOR todavía no la conoce por otro nombre. */
        origenProvisional: Boolean = false,
    ): Result<MergeOutcome> {
        if (sourceOrderId.isBlank()) {
            return Result.failure(IllegalArgumentException("mergeOrders requiere sourceOrderId"))
        }
        val toque = UUID.randomUUID().toString()
        val llave = syncOutbox.identidadUuid?.let { HttpOperationToken(id = toque, deviceId = it) }
        val onlineResult = if (detrasDeLaCola) Result.failure(IOException("detrás de lo que esta terminal tiene sin subir")) else try {
            val pedido = MergeOrdersRequest(sourceOrderId, llave, deshacerSeparacion = if (deshacerEn != null) true else null)
            api.mergeOrders(venueId, targetOrderId, pedido, overrideToken).toMergeOrdersResult()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en mergeOrders (venue=%s, target=%s, source=%s) — se encolará", venueId, targetOrderId, sourceOrderId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en mergeOrders (venue=%s, target=%s, source=%s)", venueId, targetOrderId, sourceOrderId)
            Result.failure(e)
        }

        onlineResult.onSuccess { result ->
            return Result.success(
                MergeOutcome(
                    queued = false,
                    targetTotal = result.target.total,
                    mergedOrderNumber = result.merged.orderNumber,
                    tableFreed = result.tableFreed,
                ),
            )
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                if (overrideToken != null) return Result.failure(NoConfirmadaException(if (detrasDeLaCola) JUNTAR_FALTA_SUBIR else JUNTAR_SIN_CONFIRMAR))
                val payload = JsonObject().apply {
                    addProperty("orderId", targetOrderId)
                    addProperty(if (origenProvisional) "sourceLocalOrderId" else "sourceOrderId", sourceOrderId)
                    addProperty("porCuenta", true)
                    if (deshacerEn != null) {
                        addProperty("deshacerSeparacion", true)
                        addProperty(SyncOutbox.DESCRIPCION_LOCAL, "Deshacer separación · $deshacerEn")
                    }
                }
                try {
                    syncOutbox.enqueue(venueId, SyncIntentTypes.MERGE_ORDERS, payload, id = toque)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "❌ [Tables] No se pudo guardar MERGE_ORDERS (venue=%s, target=%s, source=%s)", venueId, targetOrderId, sourceOrderId)
                    return Result.failure(e)
                }
                Timber.i("📤 [Tables] MERGE_ORDERS encolado (venue=%s, target=%s, source=%s)", venueId, targetOrderId, sourceOrderId)
                val enEspera = MergeOutcome(queued = true, targetTotal = null, mergedOrderNumber = null, tableFreed = null)
                if (deshacerEn == null || !detrasDeLaCola) return Result.success(enEspera)
                when (val desenlace = syncOutbox.resolverSinEsperarDeMas(venueId, toque)) {
                    is SyncOutbox.DesenlaceDelIntent.Aceptado -> Result.success(enEspera.copy(queued = false))
                    SyncOutbox.DesenlaceDelIntent.EnEspera -> Result.success(enEspera)
                    is SyncOutbox.DesenlaceDelIntent.Rechazado -> {
                        quitarDeRechazadas(venueId, toque)
                        val motivo = desenlace.message?.takeIf { it.isNotBlank() } ?: rechazoSinMotivo(desenlace.errorCode)
                        Result.failure(BackendHttpException(statusCode = 409, message = motivo, errorCode = desenlace.errorCode))
                    }
                    is SyncOutbox.DesenlaceDelIntent.NoSeSabe -> {
                        Timber.e("❌ [Tables] «Deshacer separación» %s sin desenlace conocido: %s", toque, desenlace.motivo)
                        Result.failure(NoConfirmadaException(DESHACER_SIN_CONFIRMAR))
                    }
                }
            }

            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("mergeOrders sin causa"))
        }
    }

    private fun Response<com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersResponse>.toMergeOrdersResult():
        Result<com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersResult> {
        val data = body()?.data
        return if (isSuccessful && data != null) {
            Result.success(data)
        } else {
            val raw = errorBody()?.string()
            val texto = parseBackendErrorMessage(raw, message())
            Result.failure(
                permisoRequeridoDe(code(), raw, texto) ?: BackendHttpException(code(), message = texto, errorCode = parseBackendErrorCode(raw)),
            )
        }
    }

    /**
     * "Cancelar cuenta" — online-primero con write-ahead (Fix "mesa fantasma"
     * en cancelación, 2026-08-07). Hasta esta fecha viajaba SIEMPRE como
     * intent porque no existía ninguna ruta online bajo `/tpv` para cancelar
     * una orden (verificado 2026-08-03 contra `tpv.routes.ts` — cero
     * `router.*` con "cancel" para `orders/:orderId`). ¿Por qué agregarla
     * ahora? El server ya cerró la "mesa fantasma" de `mergeOrders`
     * reconciliando por `tableId` en vez de `Table.currentOrderId` — pero
     * `cancelOrder` tiene el MISMO hueco (una cuenta hija de SPLIT_ORDER
     * nunca tiene `currentOrderId` apuntándole) y hasta ahora NO había
     * superficie `/tpv` no-congelada donde reconciliar, porque cancelar
     * SIEMPRE pasaba por el reducer congelado. `POST
     * tpv/venues/{venueId}/orders/{orderId}/cancel` (`orderTableController.cancelOrder`)
     * cierra ese hueco.
     *
     * Mismo patrón que [addItems] (write-ahead + online-primero, NO el de
     * [moveOrder]/[assignOrder] que siempre pasan por `sync/intents`):
     *
     * 1. [SyncOutbox.enqueue] escribe el intent PRIMERO (write-ahead) — si la
     *    respuesta online se pierde (DROP_RESPONSE), el intent ya existe y el
     *    próximo replay lo reproduce. `cancelOrder` es idempotente del lado
     *    del server (poner `status: CANCELLED` dos veces no duplica nada, a
     *    diferencia de un cobro), pero write-ahead sigue siendo la regla dura
     *    del repo para cualquier escritura online-primero.
     * 2. Intenta la ruta online. Éxito → [SyncOutbox.discardPending]: el
     *    intent write-ahead ya no hace falta.
     * 3. Fallo de RED ([TablesSyncOutcome.Retryable]) → se deja el intent
     *    PENDING tal cual, se reproduce solo al reconectar.
     * 4. Rechazo del server ([TablesSyncOutcome.Propagate] — p.ej. cuenta ya
     *    pagada, o cobro de terminal en curso) → se descarta el intent
     *    write-ahead (nunca se debe reproducir un rechazo permanente) y se
     *    propaga el [BackendHttpException] tal cual.
     *
     * Sesión PROVISIONAL (mesa recién abierta offline, [orderId] es un UUID
     * local que el server nunca vio): la ruta online exige un id REAL en la
     * URL, así que se salta directo al intent — mismo comportamiento de
     * siempre, el reducer resuelve `localOrderId` → orderId real al
     * reproducir.
     *
     * Al aplicarse libera la mesa (o la re-apunta a un cheque hermano si hay
     * multi-cheque) — el caller ([com.jaac.avoqado_tpv.features.tables.presentation.TableOrderViewModel.cancelOrder])
     * es quien limpia [TableSession] al ver éxito; esta función solo reporta
     * el resultado, nunca toca la sesión.
     *
     * Requiere el permiso `orders:cancel` — NO todo rol lo tiene por default
     * (WAITER/CASHIER no; MANAGER+ sí, ver `avoqado-server/src/lib/permissions.ts`).
     * Sin permiso: online devuelve 403 ([BackendHttpException]); reproducido
     * offline vuelve `REJECTED PERMISSION_DENIED` ([CancelOrderRejectedException]),
     * visible en cuarentena — el botón nunca se oculta por rol en esta
     * pantalla (mismo criterio que el resto de Fase 1/2: el server es el
     * candado real, esta UI no duplica esa lógica).
     */
    suspend fun cancelOrder(
        venueId: String,
        orderId: String,
        isProvisional: Boolean,
        reason: String?,
        detrasDeLaCola: Boolean = false,
    ): Result<CancelOutcome> {
        if (isProvisional) {
            return cancelOrderViaIntent(venueId, orderId, reason)
        }

        val intentId = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            addProperty("orderId", orderId)
            if (!reason.isNullOrBlank()) addProperty("reason", reason)
        }
        // Write-ahead: el intent existe ANTES de intentar la ruta online.
        syncOutbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, payload, id = intentId)
        if (detrasDeLaCola) return Result.success(CancelOutcome(queued = true))

        val onlineResult = callCancelOrder(venueId, orderId, reason)
        if (onlineResult.isSuccess) {
            // El intento online SÍ llegó — el intent write-ahead era solo la
            // red de seguridad, se descarta para que el outbox no lo reproduzca.
            syncOutbox.discardPending(intentId)
            return Result.success(CancelOutcome(queued = false))
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                // El intent ya está escrito — nada más que hacer, el próximo
                // replay lo reproduce solo.
                Timber.i("📤 [Tables] Sin conexión — CANCEL_ORDER sigue encolado (venue=%s, order=%s)", venueId, orderId)
                Result.success(CancelOutcome(queued = true))
            }

            else -> {
                // El server rechazó (o el fallo es desconocido) — nada que
                // reproducir: se descarta el intent write-ahead y se propaga
                // el error tal cual, NUNCA se deja pendiente.
                syncOutbox.discardPending(intentId)
                Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("cancelOrder sin causa"))
            }
        }
    }

    private suspend fun callCancelOrder(venueId: String, orderId: String, reason: String?): Result<Unit> = try {
        val response = api.cancelOrder(venueId, orderId, CancelOrderRequest(reason = reason))
        if (response.isSuccessful) {
            Result.success(Unit)
        } else {
            Result.failure(
                BackendHttpException(
                    statusCode = response.code(),
                    message = parseBackendErrorMessage(response.errorBody()?.string(), response.message()),
                ),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en cancelOrder (venue=%s, order=%s) — se encolará", venueId, orderId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en cancelOrder (venue=%s, order=%s)", venueId, orderId)
        Result.failure(e)
    }

    /**
     * Sesión provisional: [orderId] es un UUID local que el server nunca vio,
     * así que la ruta online (que exige un id real en la URL) no aplica — se
     * salta directo al intent, mismo mecanismo write-ahead + replay inmediato
     * que [moveOrder]/[assignOrder]. Único caller: [cancelOrder] con
     * `isProvisional = true` — por eso el payload siempre manda `localOrderId`,
     * nunca `orderId`.
     */
    private suspend fun cancelOrderViaIntent(venueId: String, orderId: String, reason: String?): Result<CancelOutcome> {
        val intentId = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            addProperty("localOrderId", orderId)
            if (!reason.isNullOrBlank()) addProperty("reason", reason)
        }
        syncOutbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, payload, id = intentId)

        val ack = acuseConTope(venueId, intentId)
        return when {
            ack == null -> Result.success(CancelOutcome(queued = true))
            ack.isAcked -> Result.success(CancelOutcome(queued = false))
            ack.isRejected -> Result.failure(CancelOrderRejectedException(ack.message ?: "No se pudo cancelar la cuenta", ack.errorCode))
            // RETRY (VERSION_CONFLICT u otro transitorio): SyncOutbox.applyAck ya lo dejó PENDING.
            else -> Result.success(CancelOutcome(queued = true))
        }
    }

    /** Rechazo de NEGOCIO de un `CANCEL_ORDER` (ack `REJECTED`) — viaja dentro de un 200 de `sync/intents`, no es HTTP. */
    class CancelOrderRejectedException(message: String, val errorCode: String?) : Exception(message)

    /**
     * "Reasignar mesero" — mismo patrón write-ahead + replay inmediato, mismo
     * motivo que [cancelOrder]: sin ruta online bajo `/tpv` (la única
     * existente, `assignOrderWaiter` vía `table.mobile.controller.ts`, vive en
     * `/mobile` — fuera de alcance para la TPV, regla dura "la TPV habla solo
     * con /api/v1/tpv").
     *
     * 🔴 Esto es lo que más importa de las 3 acciones de esta fase: la
     * atribución de propina/comisión de la plataforma cuelga de `servedById`
     * (`avoqado-server/src/services/tpv/table.tpv.service.ts::assignOrderWaiter`)
     * — un [staffId] equivocado no solo "se ve mal", desvía dinero de una
     * persona a otra. [staffId] SIEMPRE debe venir de una fila tocada en
     * [com.jaac.avoqado_tpv.features.tables.presentation.AssignWaiterSheet]
     * (poblada por [getActiveStaff]) — nunca tecleado a mano ni adivinado
     * aquí; esta función solo valida que no venga vacío.
     */
    suspend fun assignOrder(venueId: String, orderId: String, isProvisional: Boolean, staffId: String): Result<AssignOutcome> {
        if (staffId.isBlank()) {
            return Result.failure(IllegalArgumentException("assignOrder requiere staffId"))
        }
        val intentId = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            if (isProvisional) addProperty("localOrderId", orderId) else addProperty("orderId", orderId)
            addProperty("staffId", staffId)
        }
        syncOutbox.enqueue(venueId, SyncIntentTypes.ASSIGN_ORDER, payload, id = intentId)

        val ack = acuseConTope(venueId, intentId)
        return when {
            ack == null -> Result.success(AssignOutcome(queued = true, version = null))
            ack.isAcked -> Result.success(AssignOutcome(queued = false, version = ack.result?.intOrNull("version")))
            ack.isRejected -> Result.failure(AssignOrderRejectedException(ack.message ?: "No se pudo reasignar la cuenta", ack.errorCode))
            else -> Result.success(AssignOutcome(queued = true, version = null))
        }
    }

    /** Rechazo de NEGOCIO de un `ASSIGN_ORDER` (ack `REJECTED`) — viaja dentro de un 200 de `sync/intents`, no es HTTP. */
    class AssignOrderRejectedException(message: String, val errorCode: String?) : Exception(message)

    /**
     * "Personal asignable" — `GET tpv/venues/{venueId}/staff/assignable`.
     * Lectura pura, mismo criterio que [getTables]: nunca se encola. Fuente
     * del picker de [com.jaac.avoqado_tpv.features.tables.presentation.AssignWaiterSheet]
     * — gateada `orders:update` (el MISMO permiso que exige `ASSIGN_ORDER`,
     * WAITER lo tiene por default). Ver KDoc de
     * [com.jaac.avoqado_tpv.features.tables.data.api.dto.ActiveStaffResponse]
     * para la historia (Fix 2, 2026-08-07): antes apuntaba a
     * `time-entries/active`, MANAGER+, que dejaba a un mesero reasignar sin
     * poder ver a quién.
     */
    suspend fun getActiveStaff(venueId: String): Result<List<ActiveStaffMember>> = try {
        val response = api.getActiveStaff(venueId)
        val data = response.body()?.data
        if (response.isSuccessful && data != null) {
            Result.success(
                data.filter { it.staffId.isNotBlank() }.map {
                    ActiveStaffMember(
                        staffId = it.staffId,
                        name = "${it.staff.firstName} ${it.staff.lastName}".trim(),
                        onBreak = it.status == "ON_BREAK",
                        employeeCode = it.staff.employeeCode,
                    )
                },
            )
        } else {
            Result.failure(
                BackendHttpException(statusCode = response.code(), message = parseBackendErrorMessage(response.errorBody()?.string(), response.message())),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getActiveStaff (venue=%s)", venueId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getActiveStaff (venue=%s)", venueId)
        Result.failure(e)
    }

    // ══════════════════════════════════════════════════════════════════
    // Fase 3 (2026-08-03) — SPLIT_BY_SEAT · APPLY_SERVICE_CHARGE · UPDATE_DETAILS
    // Los últimos 3 intents de los 14 — cierran la auditoría de completitud
    // original. Ver `.superpowers/sdd/2026-07-24-tpv-plan-c-modulo-mesas/fase-3-report.md`.
    // ══════════════════════════════════════════════════════════════════

    /**
     * "Cargos por servicio disponibles" — `GET tpv/venues/{venueId}/service-charges`
     * (🆕 companion de lectura agregado en esta fase — ver KDoc de
     * [com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService.getServiceCharges]).
     * Lectura pura, mismo criterio que [getAvailableDiscounts]: nunca se encola.
     */
    suspend fun getAvailableServiceCharges(venueId: String): Result<List<AvailableServiceCharge>> = try {
        val response = api.getServiceCharges(venueId)
        val data = response.body()?.data
        if (response.isSuccessful && data != null) {
            Result.success(
                data.map {
                    AvailableServiceCharge(
                        id = it.id,
                        name = it.name,
                        type = it.type,
                        value = it.value,
                        taxable = it.taxable,
                        autoApplyMinCovers = it.autoApplyMinCovers,
                    )
                },
            )
        } else {
            Result.failure(
                BackendHttpException(statusCode = response.code(), message = parseBackendErrorMessage(response.errorBody()?.string(), response.message())),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Timber.w(e, "⚠️ [Tables] Sin red en getAvailableServiceCharges (venue=%s)", venueId)
        Result.failure(e)
    } catch (e: Exception) {
        Timber.e(e, "❌ [Tables] Fallo inesperado en getAvailableServiceCharges (venue=%s)", venueId)
        Result.failure(e)
    }

    /**
     * "Aplicar cargo por servicio" — `POST tpv/venues/{venueId}/orders/{orderId}/service-charges`.
     * Manual override del auto-apply por comensales (`ServiceCharge.autoApplyMinCovers`)
     * — vive en "Cobrar" ([com.jaac.avoqado_tpv.features.tables.presentation.TableCheckoutViewModel],
     * no [TableOrderViewModel]) por el MISMO motivo que [applyDiscount]: afecta el
     * TOTAL que se está por cobrar, y solo se alcanza con el cheque YA cargado
     * (`orderId` siempre real, nunca un UUID local — mismo criterio que [applyDiscount]).
     *
     * Online-first, se encola (`APPLY_SERVICE_CHARGE`) si la falla es transitoria
     * — mismo patrón exacto que [applyDiscount]. Sin write-ahead: la ruta online
     * no acepta ninguna llave de idempotencia; el server rechaza (400, "Ese cobro
     * ya está aplicado a la cuenta") un DROP_RESPONSE reproducido dos veces —
     * cuarentena visible, nunca cobra el cargo por servicio dos veces.
     */
    suspend fun applyServiceCharge(venueId: String, orderId: String, serviceChargeId: String): Result<ServiceChargeOutcome> {
        if (serviceChargeId.isBlank()) {
            return Result.failure(IllegalArgumentException("applyServiceCharge requiere serviceChargeId"))
        }
        // hz:6d7988af:D4, la misma llave: el POST lleva la llave del toque y, si falla por red, la cola usa ESE id. Si el POST sí
        // entró y se perdió la respuesta, el SERVIDOR ve su recibo y el reenvío no vuelve a poner el cargo (ni aunque ya lo quitaran).
        val toque = UUID.randomUUID().toString()
        val llave = syncOutbox.identidadUuid?.let { HttpOperationToken(id = toque, deviceId = it) }
        val onlineResult = if (esperaSuSeparacion(venueId, orderId)) detrasDeSuSeparacion() else try {
            api.applyServiceCharge(venueId, orderId, ApplyServiceChargeRequest(serviceChargeId = serviceChargeId, httpOperation = llave))
                .toApplyServiceChargeResult()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en applyServiceCharge (venue=%s, order=%s) — se encolará", venueId, orderId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en applyServiceCharge (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        }

        onlineResult.onSuccess { totals ->
            return Result.success(ServiceChargeOutcome(queued = false, total = totals.total, serviceChargeAmount = totals.serviceChargeAmount))
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                val payload = JsonObject().apply {
                    addProperty("orderId", orderId)
                    addProperty("serviceChargeId", serviceChargeId)
                }
                syncOutbox.enqueue(venueId, SyncIntentTypes.APPLY_SERVICE_CHARGE, payload, id = toque)
                Timber.i("📤 [Tables] Sin conexión — APPLY_SERVICE_CHARGE encolado (venue=%s, order=%s)", venueId, orderId)
                Result.success(ServiceChargeOutcome(queued = true, total = null, serviceChargeAmount = null))
            }

            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("applyServiceCharge sin causa"))
        }
    }

    private fun Response<com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyServiceChargeResponse>.toApplyServiceChargeResult():
        Result<com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderTotals> {
        val data = body()?.data
        return if (isSuccessful && data != null) {
            Result.success(data)
        } else {
            Result.failure(BackendHttpException(statusCode = code(), message = parseBackendErrorMessage(errorBody()?.string(), message())))
        }
    }

    data class ServiceChargeOutcome(val queued: Boolean, val total: BigDecimal?, val serviceChargeAmount: BigDecimal?)

    /**
     * "Quitar cargo por servicio YA aplicado" — `DELETE
     * tpv/venues/{venueId}/orders/{orderId}/service-charges/{orderServiceChargeId}`.
     * Cierra el ÚLTIMO hueco de paridad con Android
     * (`paridad-android-tpv.md`, Hallazgo #4, 2026-08-06) — hasta el commit
     * `a0470a74` de `avoqado-server` el servicio existía
     * (`service-charge.mobile.service.ts::removeServiceCharge`) pero la ruta
     * DELETE solo estaba montada bajo `/mobile`; ahora existe bajo `/tpv`,
     * espejo BYTE-IDÉNTICO de esa cadena incluido `checkTableOwnership('order')`
     * (deshacer un cargo en la mesa de otro mesero es exactamente el cruce
     * que ese guard existe para impedir).
     *
     * SIEMPRE online — MISMO razonamiento que [removeDiscount]: no existe
     * intent `REMOVE_SERVICE_CHARGE` en el contrato de 14 tipos
     * (`avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.1/§5) —
     * aplicar un cargo se puede encolar (`APPLY_SERVICE_CHARGE`, ver
     * [applyServiceCharge]); quitarlo no. Un fallo de red NUNCA se encola ni
     * se disfraza de "guardado" — se propaga como
     * [RemoveServiceChargeRequiresConnectionException] con un mensaje
     * explícito, mismo patrón que [RemoveDiscountRequiresConnectionException].
     */
    suspend fun removeServiceCharge(venueId: String, orderId: String, orderServiceChargeId: String): Result<ServiceChargeOutcome> {
        if (esperaSuSeparacion(venueId, orderId)) return Result.failure(RemoveServiceChargeRequiresConnectionException(CAMBIO_POR_SINCRONIZAR))
        val onlineResult = try {
            api.removeServiceCharge(venueId, orderId, orderServiceChargeId).toApplyServiceChargeResult()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en removeServiceCharge (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en removeServiceCharge (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        }

        onlineResult.onSuccess { totals ->
            return Result.success(ServiceChargeOutcome(queued = false, total = totals.total, serviceChargeAmount = totals.serviceChargeAmount))
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> Result.failure(RemoveServiceChargeRequiresConnectionException())
            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("removeServiceCharge sin causa"))
        }
    }

    /**
     * "Dividir por puesto" — `POST tpv/venues/{venueId}/orders/{orderId}/split-by-seat`.
     * Sin body: el servicio agrupa los items YA enviados por `seat` — el asiento
     * más bajo se queda en la cuenta original, el resto se mueve a cuentas nuevas
     * (una por asiento), TODO dentro de una sola `prisma.$transaction` del lado
     * del server (`orderMobileService.splitOrderBySeat`) — o se dividen TODOS los
     * asientos, o ninguno, mismo principio todo-o-nada que [mergeOrders]
     * (contrato rules §2.5: "SPLIT_ORDER resuelve las referencias todo-o-nada").
     * Aquí no hay ninguna referencia (`itemIds`) que el cliente arme — la única
     * que existe es `orderId` mismo, resuelto una sola vez por
     * [com.jaac.avoqado_tpv.features.tables.presentation.TableOrderViewModel]
     * ANTES de llamar, así que "todo o nada" lo garantiza la transacción del
     * server sin que este método necesite ensamblar ni fragmentar nada — UNA
     * sola llamada, nunca una por asiento.
     *
     * ⚠️ Gap real documentado (no arreglable desde este repo): `addOrderItemsSchema`
     * del server (`avoqado-server/src/schemas/tpv.schema.ts:334`) NO acepta
     * `seat` al mandar una ronda por `/tpv` — verificado 2026-08-03 contra el
     * Zod real. Una cuenta que SOLO recibió rondas desde esta TPV nunca tiene
     * items con `seat` asignado, así que el server siempre rechaza con "Se
     * necesitan al menos dos asientos con artículos para dividir por puesto"
     * (`order.mobile.service.ts:1320`) — un rechazo de negocio limpio, propagado
     * tal cual, NUNCA un crash. La acción es real y queda reachable para el día
     * en que otro cliente (Android/iOS, que SÍ soportan `seat`) sembró los
     * asientos de esta cuenta antes de que la TPV la cobre.
     *
     * Sin write-ahead — mismo razonamiento que [mergeOrders]: la
     * ruta online no acepta ninguna llave de idempotencia. Un DROP_RESPONSE
     * reproducido encuentra los items YA movidos → mismo rechazo de "menos de
     * dos asientos" en el segundo intento, cuarentena visible, nunca divide dos
     * veces.
     */
    suspend fun splitOrderBySeat(venueId: String, orderId: String): Result<SplitBySeatOutcome> {
        val onlineResult = if (esperaSuSeparacion(venueId, orderId)) detrasDeSuSeparacion() else try {
            api.splitOrderBySeat(venueId, orderId).toSplitBySeatResult()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "⚠️ [Tables] Sin red en splitOrderBySeat (venue=%s, order=%s) — se encolará", venueId, orderId)
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ [Tables] Fallo inesperado en splitOrderBySeat (venue=%s, order=%s)", venueId, orderId)
            Result.failure(e)
        }

        onlineResult.onSuccess { result ->
            return Result.success(
                SplitBySeatOutcome(queued = false, createdCount = result.created.size, sourceSeat = result.source.seat),
            )
        }

        return when (classifyTablesSyncFailure(onlineResult.exceptionOrNull())) {
            is TablesSyncOutcome.Retryable -> {
                val payload = JsonObject().apply { addProperty("orderId", orderId) }
                syncOutbox.enqueue(venueId, SyncIntentTypes.SPLIT_BY_SEAT, payload)
                Timber.i("📤 [Tables] Sin conexión — SPLIT_BY_SEAT encolado (venue=%s, order=%s)", venueId, orderId)
                Result.success(SplitBySeatOutcome(queued = true, createdCount = null, sourceSeat = null))
            }

            else -> Result.failure(onlineResult.exceptionOrNull() ?: IllegalStateException("splitOrderBySeat sin causa"))
        }
    }

    private fun Response<com.jaac.avoqado_tpv.features.tables.data.api.dto.SplitOrderBySeatResponse>.toSplitBySeatResult():
        Result<com.jaac.avoqado_tpv.features.tables.data.api.dto.SplitBySeatResult> {
        val data = body()?.data
        return if (isSuccessful && data != null) {
            Result.success(data)
        } else {
            Result.failure(BackendHttpException(statusCode = code(), message = parseBackendErrorMessage(errorBody()?.string(), message())))
        }
    }

    data class SplitBySeatOutcome(val queued: Boolean, val createdCount: Int?, val sourceSeat: Int?)

    /**
     * "Editar detalles de la cuenta" (comensales, nombre) — SIEMPRE vía intent,
     * mismo patrón write-ahead + replay inmediato que [moveOrder]/[cancelOrder]/
     * [assignOrder]: **cero ruta online** bajo `/tpv` para `UPDATE_DETAILS`
     * (verificado 2026-08-03 — `orderMobileService.updateOrderDetails` solo
     * existe del lado del reducer de replay, sin ningún `router.*` que la llame
     * en `tpv.routes.ts`). Funciona con sesión provisional también (mismo
     * criterio que `moveOrder`: `resolveOrderId` del reducer acepta `localOrderId`
     * para los 7 tipos que delegan en `applyOrderMutation`).
     *
     * Aditivo y parcial: solo los campos no-null cambian (`name`/`covers` en el
     * payload) — el server (`updateOrderDetails`) trata null/ausente como "no
     * tocar", nunca como "borrar". Al menos uno de los dos debe venir para que
     * la llamada tenga sentido (guard abajo).
     */
    suspend fun updateOrderDetails(
        venueId: String,
        orderId: String,
        isProvisional: Boolean,
        name: String?,
        covers: Int?,
    ): Result<UpdateDetailsOutcome> {
        if (name == null && covers == null) {
            return Result.failure(IllegalArgumentException("updateOrderDetails requiere al menos un campo a cambiar"))
        }
        val intentId = UUID.randomUUID().toString()
        val payload = JsonObject().apply {
            if (isProvisional) addProperty("localOrderId", orderId) else addProperty("orderId", orderId)
            if (name != null) addProperty("name", name)
            if (covers != null) addProperty("covers", covers)
        }
        syncOutbox.enqueue(venueId, SyncIntentTypes.UPDATE_DETAILS, payload, id = intentId)

        val ack = acuseConTope(venueId, intentId)
        return when {
            ack == null -> Result.success(UpdateDetailsOutcome(queued = true))
            ack.isAcked -> Result.success(UpdateDetailsOutcome(queued = false))
            ack.isRejected -> Result.failure(UpdateDetailsRejectedException(ack.message ?: "No se pudieron actualizar los detalles", ack.errorCode))
            // RETRY (VERSION_CONFLICT u otro transitorio): SyncOutbox.applyAck ya lo dejó PENDING.
            else -> Result.success(UpdateDetailsOutcome(queued = true))
        }
    }

    /** Rechazo de NEGOCIO de un `UPDATE_DETAILS` (ack `REJECTED`) — viaja dentro de un 200 de `sync/intents`, no es HTTP. */
    class UpdateDetailsRejectedException(message: String, val errorCode: String?) : Exception(message)

    data class UpdateDetailsOutcome(val queued: Boolean)

    data class MergeOutcome(val queued: Boolean, val targetTotal: BigDecimal?, val mergedOrderNumber: String?, val tableFreed: Boolean?)

    data class CancelOutcome(val queued: Boolean)

    data class AssignOutcome(val queued: Boolean, val version: Int?)

    /** Cortesía de un artículo puntual falló y NO es un rechazo de negocio del server — nunca se encola, ver KDoc de [compOrder]. */
    class ItemCompRequiresConnectionException(
        mensaje: String = "La cortesía de productos ya enviados necesita conexión — inténtalo cuando el equipo esté en línea.",
    ) : Exception(mensaje)

    /** Se mandó con el PIN del gerente y no supimos si pasó: no se encola, se revisa la cuenta. */
    class NoConfirmadaException(message: String = "No pudimos confirmar la cortesía. Revisa la cuenta") : Exception(message)

    /**
     * D2 (hz:2a215c44:D2): un descuento que NO es de toda la cuenta falló por red. La cola no sabe aplicarlo: el SERVIDOR sólo contesta
     * «ya está» si al reenviarlo la cuenta ya lo trae. No sabemos si el toque llegó (la respuesta pudo perderse), así que el texto es cierto
     * en los dos casos, como [NoConfirmadaException] (Codex r7 y r8: adivinarlo desde la cuenta fallaba). Pide revisar cuando la
     * cuenta se sincronice, no antes: la fila frena el cobro hasta entonces y una lectura de antes puede no traerlo todavía (Codex r11 #1). Ver KDoc de [applyDiscount].
     */
    class ScopedDiscountRequiresConnectionException(
        mensaje: String = "Sin conexión: no pudimos confirmar el descuento. Cuando la cuenta se sincronice, revisa el total: si el descuento falta y todavía corresponde, dalo otra vez.",
    ) : Exception(mensaje)

    /** Quitar un descuento aplicado falló y NO es un rechazo de negocio del server — nunca se encola, ver KDoc de [removeDiscount]. */
    class RemoveDiscountRequiresConnectionException(
        mensaje: String = "Quitar un descuento aplicado necesita conexión — inténtalo cuando el equipo esté en línea.",
    ) : Exception(mensaje)

    /** El cupón no se pudo confirmar (red o SERVIDOR): pudo haber entrado, así que se revisa la cuenta. Ver [applyCoupon]. */
    class CuponSinConfirmarException(
        mensaje: String = "No pudimos confirmar el cupón. Revisa la cuenta antes de volver a aplicarlo.",
    ) : Exception(mensaje)

    /** Quitar un cargo por servicio aplicado falló y NO es un rechazo de negocio del server — nunca se encola, ver KDoc de [removeServiceCharge]. */
    class RemoveServiceChargeRequiresConnectionException(
        mensaje: String = "Quitar un cargo por servicio necesita conexión — inténtalo cuando el equipo esté en línea.",
    ) : Exception(mensaje)

    /** hz:14c40593:D5: la cuenta NO se separó: el mensaje es lo que lee el MESERO. */
    class CuentaNoSeparadaException(message: String) : Exception(message)

    /** hz:14c40593:D5: la separación se guardó pero esta terminal no puede saber qué pasó con ella. Pudo entrar: no se abre la cuenta nueva. */
    class SeparacionSinConfirmarException(mesa: String) :
        Exception("No se pudo confirmar si la cuenta se separó. Revisa «$mesa» antes de intentarlo otra vez.")

    data class DiscountOutcome(val queued: Boolean, val amount: BigDecimal?, val newOrderTotal: BigDecimal?)

    data class CompOutcome(val queued: Boolean, val total: BigDecimal?, val version: Int?)

    data class MoveOutcome(val queued: Boolean, val targetTableId: String, val version: Int?)

    /** PESOS → centavos, SOLO para el wire de [payCash] — ver su KDoc. */
    private fun BigDecimal.toCents(): Int = this.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toInt()

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.intOrNull(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun JsonObject.jsonObjectOrNull(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    /**
     * Resultado de [payCash]. `queued=true` = escrito/sigue en el outbox, NUNCA
     * un error para la UI. `receiptUrl`/`autofacturaAvailable` solo llegan
     * pobladas cuando `queued=false` (el server ya generó el `digitalReceipt`
     * — un intent que sigue PENDING todavía no tiene uno).
     */
    data class PayCashOutcome(
        val paymentId: String?,
        val orderNumber: String?,
        val queued: Boolean,
        val receiptUrl: String? = null,
        val autofacturaAvailable: Boolean = false,
        /** hz:80ad6cb1:D2: el intent de la cola (= la llave del `Payment`): la cuenta que ya se ve quizá no lo trae. */
        val intentId: String? = null,
    )

    /**
     * hz:f0b1dac7:D1 (founder «A», 11-dic): cierra EN VIVO una cuenta regalada completa con un efectivo de $0.00, sin la cola (ver
     * [CierreEnCeroApi]). Nada se guarda en la terminal: o el SERVIDOR contesta, o no se cerró.
     * - 2xx → cerrada (`queued = false`).
     * - 4xx → [PayCashRejectedException] con el texto del SERVIDOR («Esta cuenta debe…», la mesa es de otro…).
     * - Sin respuesta o 5xx → [CierreSinRespuestaException]: pudo cerrarse; reintentar con la MISMA [llave] devuelve ese cierre, nunca otro.
     */
    suspend fun cerrarEnCero(venueId: String, orderId: String, llave: String, caja: String? = null): Result<PayCashOutcome> = try {
        val response = cierreEnCeroApi.cerrar(venueId, orderId, CierreEnCeroRequest(idempotencyKey = llave, cashDrawerSessionId = caja))
        when {
            response.isSuccessful -> {
                val pago = response.body()?.jsonObjectOrNull("payment")
                val recibo = pago?.jsonObjectOrNull("digitalReceipt")
                Result.success(
                    PayCashOutcome(
                        paymentId = pago?.stringOrNull("paymentId"),
                        orderNumber = pago?.stringOrNull("orderNumber"),
                        queued = false,
                        receiptUrl = recibo?.stringOrNull("receiptUrl"),
                        autofacturaAvailable = recibo?.booleanOrNull("autofacturaAvailable") ?: false,
                    ),
                )
            }
            response.code() >= 500 -> Result.failure(CierreSinRespuestaException())
            else -> {
                val texto = parseBackendErrorMessage(response.errorBody()?.string(), "El sistema no aceptó el cierre (${response.code()})")
                // El SERVIDOR lo dice en inglés cuando otra caja ya la cobró.
                val legible = if (texto.contains("already paid", ignoreCase = true)) CUENTA_YA_CERRADA else "$texto No se cerró."
                Result.failure(PayCashRejectedException(legible, null))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] Cierre en \$0.00 sin respuesta (venue=%s, order=%s)", venueId, orderId)
        Result.failure(CierreSinRespuestaException())
    }

    /** hz:f0b1dac7:D1: el cierre en $0.00 salió y no volvió respuesta: pudo entrar. Se reintenta con la misma llave. */
    class CierreSinRespuestaException : Exception(CIERRE_SIN_RESPUESTA)

    /** Rechazo de NEGOCIO de un `PAY_CASH` (ack `REJECTED`) — no es HTTP, viaja dentro de un 200 de `sync/intents`. */
    class PayCashRejectedException(message: String, val errorCode: String?) : Exception(message)

    /**
     * D19: el cobro se escribió en la cola pero esta terminal no puede saber qué pasó con él (no pudo leer su fila, o la base
     * no dejó guardar una respuesta de esa misma pasada). Pudo entrar: no se vuelve a cobrar hasta releer la cuenta.
     */
    class PayCashSinConfirmarException : Exception(COBRO_SIN_CONFIRMAR)

    /** D19: el cobro ni siquiera se pudo escribir en la cola (la caja cerrada, el permiso, el disco): nada se cobró. */
    class PayCashNoGuardadoException(message: String) : Exception(message)

    /** Espejo del payload que el reducer del server espera para `ADD_ITEMS` — ver `applyAddItems` en `sync.mobile.service.ts`. */
    private data class AddItemsIntentPayload(
        val orderId: String,
        val items: List<AddOrderItemRequest>,
    )

    /** Resultado de [openTable] — ver su KDoc para la semántica de cada campo. */
    data class TableOpenOutcome(
        val orderId: String,
        val orderNumber: String?,
        val version: Int,
        val isProvisional: Boolean,
        /** `false` = la mesa ya tenía cuenta (otro aparato la abrió antes, haya mandado algo o no) y es ésa. */
        val isNewOrder: Boolean = true,
    )

    companion object {
        /**
         * Espejo por nombre EXACTO del permiso del server (`src/lib/permissions.ts`).
         * Un nombre mal escrito NO truena: `hasPermission` devuelve `false` en
         * silencio y el cajero se queda otra vez sin poder cobrar — por eso vive
         * en una constante y no suelto en la línea de la llamada.
         */
        const val PERMISSION_PAY_ANY = "tables:pay-any"

        /** Con el que el SERVIDOR calcula `viewer.canManageAllTables`. */
        const val PERMISSION_MANAGE_ALL = "tables:manage-all"

        internal const val JUNTAR_SIN_CONFIRMAR = "No pudimos confirmar si las cuentas se juntaron. Revisa la cuenta"
        internal const val DESHACER_SIN_CONFIRMAR = "No pudimos confirmar si la separación se deshizo. Revisa la cuenta"
        internal const val JUNTAR_FALTA_SUBIR = "No se juntaron: falta subir lo de estas cuentas. Intenta otra vez en un momento"

        private const val OPTIMISTIC_ITEM_ID_PREFIX = "pending-"

        /** El tope de `baseItemIds` en el SERVIDOR (`TOPE_BASE_DE_LA_COLA`): con más, rechaza la fila. */
        private const val TOPE_DE_LO_VISTO = 500

        private const val VERSION_CONFLICT = "VERSION_CONFLICT"

        /** D19: la duda — el cobro pudo entrar. */
        const val COBRO_SIN_CONFIRMAR =
            "No se pudo confirmar este cobro. NO lo vuelvas a cobrar: revisa la cuenta en un momento (si ya quedó en $0, sal con la flecha). La propina se quitó para no cobrarla dos veces."

        /** D19: nada se escribió y no hay otra razón que decir. */
        /** hz:f0b1dac7:D1. */
        const val CIERRE_SIN_RESPUESTA = "El servidor no contestó. Toca «Cerrar cuenta (\$0.00)» otra vez: no se cierra dos veces."
        const val CUENTA_YA_CERRADA = "Esta cuenta ya está cerrada."
        const val COBRO_NO_GUARDADO = "No se pudo guardar el cobro en esta terminal: no se cobró. Intenta otra vez."

        /**
         * hz:14c40593:D5: lo que la cola no sabe hacer, con una separación (o su «Deshacer») de la cuenta todavía sin subir: no salió, y con
         * internet «necesita conexión» sería mentira. Lo dicen igual el descuento de un producto, la cortesía y «Quitar».
         */
        const val CAMBIO_POR_SINCRONIZAR = "Esta cuenta tiene un cambio por sincronizar: espera a que se sincronice e intenta otra vez."

        /** hz:14c40593:D5: ni siquiera se escribió en la cola: no se separó nada. */
        const val SEPARACION_NO_GUARDADA = "No se pudo guardar en esta terminal: la cuenta no se separó. Intenta otra vez."

        /** D19: el SERVIDOR rechazó sin texto (su acuse repetido sólo trae el código). */
        fun rechazoSinMotivo(errorCode: String?): String =
            "El sistema no aceptó este cobro" + (errorCode?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") +
                ". Queda en «Acciones rechazadas» de Mesas: avisa al gerente antes de volver a cobrar esta mesa."

        /**
         * True si [detail] es el `OrderDetail` OPTIMISTA que [addItems] arma
         * cuando la ronda se encoló sin red (ver KDoc de `optimisticAddItemsResult`
         * arriba) — `TableOrderScreen` (Task 7) lo usa para pintar "Por
         * sincronizar" en vez de "Enviada a cocina", sin adivinar por su cuenta
         * cuál es la señal: el prefijo `"pending-"` en los ids de línea es el
         * contrato DOCUMENTADO de esa función, no un accidente de
         * implementación que la pantalla no debería conocer.
         */
        fun wasQueuedOffline(detail: OrderDetail): Boolean =
            detail.items.isNotEmpty() && detail.items.all { it.id.startsWith(OPTIMISTIC_ITEM_ID_PREFIX) }
    }
}

/**
 * Mapper del catálogo de Mesas. Top-level `internal` (antes un miembro privado de [TablesRepository]) para poder probar la
 * lectura de la familia sin construir el repositorio. La familia se arma UNA vez aquí; null = producto suelto.
 */
internal fun ProductCatalogDto.toMenuProduct(catalogAt: String? = null): MenuProduct = MenuProduct(
    id = id,
    name = name,
    price = price,
    categoryId = categoryId,
    imageUrl = imageUrl,
    color = color,
    active = active,
    modifierGroups = modifierGroups.orEmpty().mapNotNull { wrapper ->
        val group = wrapper.group
        MenuModifierGroup(
            id = group.id,
            name = group.name,
            // hz:5fad4f26:D12: como «Cobrar» (D9 r1 #4): con `allowMultiple`, false = radio y true = casillas; sin él, el `type` de antes.
            type = when (group.allowMultiple) {
                true -> "MULTIPLE_CHOICE"
                false -> "SINGLE_CHOICE"
                null -> group.type
            },
            required = group.required,
            modifiers = group.modifiers.orEmpty().map { MenuModifier(id = it.id, name = it.name, price = it.price, maxQuantity = it.maxQuantity) },
            minSelections = group.minSelections,
            maxSelections = group.maxSelections,
            allowMultiple = group.allowMultiple ?: false,
            allowRepeat = group.allowRepeat,
        )
    },
    familia = datosDeFamiliaDeDto(productGroupId, productGroupName, productGroupImageUrl, variantOptions),
    catalogAt = catalogAt,
)
