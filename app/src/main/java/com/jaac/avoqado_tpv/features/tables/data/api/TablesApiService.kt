package com.jaac.avoqado_tpv.features.tables.data.api

import com.jaac.avoqado_tpv.features.tables.data.api.dto.ActiveStaffResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddItemsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyDiscountRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyDiscountResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyServiceChargeRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyServiceChargeResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AvailableDiscountsResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AvailableServiceChargesResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CancelOrderRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CancelOrderResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CategoryCatalogDto
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.FloorElementsResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenTableRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenTableResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderDetailResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ProductsCatalogResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SimpleSuccessResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SplitOrderBySeatResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SplitOrderRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SplitOrderResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.TablesResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path

/**
 * Retrofit del módulo Mesas — **SOLO** `tpv/…` (regla dura del plan: "La TPV
 * habla solo con /api/v1/tpv"). `TablesApiServiceContractTest` falla si
 * alguna ruta se cuela con otro prefijo (`mobile/`, `dashboard/`).
 *
 * Separado a propósito del `ApiService.kt` legacy que usa
 * `features/ordering/` — el plan (D-3) prohíbe que `features/tables/` importe
 * de `features/ordering/` ni `features/checkout/`, así que este módulo tiene
 * su propio Retrofit aunque algunos endpoints coincidan en el server (p.ej.
 * `tpv/venues/{venueId}/tables`, que `ApiService.kt` también expone para el
 * plano legacy). Cada `@GET/@POST/@PATCH` está verificado 2026-07-28 contra
 * `avoqado-server/src/routes/tpv.routes.ts` — el KDoc de cada método cita el
 * controller real, no una suposición del plan.
 *
 * Todos los métodos usan `Response<T>` (no bodies "pelones") — mismo patrón
 * que `ApiService.kt` ya establecido en este repo, para que `TablesRepository`
 * (Task 4) pueda leer `response.code()`/`response.isSuccessful` y clasificar
 * fallas con `classifySyncFailure` (Plan A).
 */
interface TablesApiService {

    // ========== Plano y mesas ==========

    /**
     * `GET /tpv/venues/{venueId}/tables` → `tableController.getTables`
     * (`tpv.routes.ts:3499`). Sin `checkFeatureAccess` — leer el plano no
     * requiere TABLE_SERVICE, solo abrir/operar una mesa lo requiere.
     */
    @GET("tpv/venues/{venueId}/tables")
    suspend fun getTables(@Path("venueId") venueId: String): Response<TablesResponse>

    /**
     * `GET /tpv/venues/{venueId}/floor-elements` → `floorElementController.getFloorElements`
     * (`tpv.routes.ts:3650`).
     */
    @GET("tpv/venues/{venueId}/floor-elements")
    suspend fun getFloorElements(@Path("venueId") venueId: String): Response<FloorElementsResponse>

    /**
     * `POST /tpv/venues/{venueId}/tables/{tableId}/open` → `tableController.openTable`
     * (`tpv.routes.ts:3804`, `checkFeatureAccess('TABLE_SERVICE')`). Reusa la
     * cuenta activa si existe, o crea una orden DINE_IN vacía y marca la mesa
     * OCCUPIED. Body: `{ covers? }`.
     */
    @POST("tpv/venues/{venueId}/tables/{tableId}/open")
    suspend fun openTable(
        @Path("venueId") venueId: String,
        @Path("tableId") tableId: String,
        @Body body: OpenTableRequest,
    ): Response<OpenTableResponse>

    /**
     * `POST /tpv/venues/{venueId}/tables/{tableId}/clear` → `tableController.clearTable`
     * (`tpv.routes.ts:3630`, `checkFeatureAccess('TABLE_SERVICE')`). Rechaza si
     * queda alguna cuenta abierta de la mesa sin pagar. Sin body.
     */
    @POST("tpv/venues/{venueId}/tables/{tableId}/clear")
    suspend fun clearTable(
        @Path("venueId") venueId: String,
        @Path("tableId") tableId: String,
    ): Response<SimpleSuccessResponse>

    // ========== Cuenta / cheque ==========

    /**
     * `GET /tpv/venues/{venueId}/orders/{orderId}` → `orderController.getOrder`
     * (`tpv.routes.ts:825`, `checkPermission('orders:read')`). El detalle
     * completo del cheque — usar para refrescar `TableOrderScreen` tras un
     * `VERSION_CONFLICT`.
     */
    @GET("tpv/venues/{venueId}/orders/{orderId}")
    suspend fun getOrder(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
    ): Response<OrderDetailResponse>

    /**
     * `PATCH /tpv/venues/{venueId}/orders/{orderId}/items` → `orderController.addItemsToOrder`
     * (`tpv.routes.ts:3908`). 🔴 Es **PATCH**, no POST — el ejemplo del plan
     * (Task 2 Step 4) mostraba `@POST`; la ruta real registrada es
     * `router.patch(...)`. CAS real sobre `version` (409 si no coincide).
     */
    @PATCH("tpv/venues/{venueId}/orders/{orderId}/items")
    suspend fun addItems(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: AddItemsRequest,
    ): Response<OrderDetailResponse>

    /**
     * `POST /tpv/venues/{venueId}/orders/{orderId}/split` → `orderTableController.splitOrder`
     * (`tpv.routes.ts:3749`, `checkFeatureAccess('TABLE_SERVICE')` +
     * `checkPermission('orders:update')`). "Separar cuenta": mueve los items
     * seleccionados a una cuenta NUEVA en la misma mesa.
     */
    @POST("tpv/venues/{venueId}/orders/{orderId}/split")
    suspend fun splitOrder(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: SplitOrderRequest,
    ): Response<SplitOrderResponse>

    /**
     * `POST /tpv/venues/{venueId}/orders/{orderId}/split-by-seat` →
     * `orderTableController.splitOrderBySeat` (`tpv.routes.ts:3762`). "Dividir
     * por puesto": un cheque por asiento, atómico. Sin body.
     */
    @POST("tpv/venues/{venueId}/orders/{orderId}/split-by-seat")
    suspend fun splitOrderBySeat(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
    ): Response<SplitOrderBySeatResponse>

    /**
     * `POST /tpv/venues/{venueId}/orders/{orderId}/merge` → `orderTableController.mergeOrders`
     * (`tpv.routes.ts:3776`). "Fusionar cuentas": vuelca los items de
     * `sourceOrderId` en `orderId` (el destino) y cancela el origen.
     */
    @POST("tpv/venues/{venueId}/orders/{orderId}/merge")
    suspend fun mergeOrders(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: MergeOrdersRequest,
        @Header("X-Permission-Override") overrideToken: String? = null,
    ): Response<MergeOrdersResponse>

    /**
     * `POST /tpv/venues/{venueId}/orders/{orderId}/cancel` →
     * `orderTableController.cancelOrder` (`tpv.routes.ts`, `checkFeatureAccess('TABLE_SERVICE')`
     * + `checkPermission('orders:cancel')` + `checkTableOwnership('order')`,
     * 2026-08-07). "Cancelar cuenta" — hasta esta fecha la ÚNICA acción de
     * mesa sin ruta online bajo `/tpv` (ver KDoc de
     * [com.jaac.avoqado_tpv.features.tables.data.TablesRepository.cancelOrder]
     * para el patrón write-ahead + online-primero que la consume). Body:
     * `{ reason? }`. Rechaza (400) si la cuenta ya está pagada, o (409) si hay
     * un cobro de terminal en curso.
     */
    @POST("tpv/venues/{venueId}/orders/{orderId}/cancel")
    suspend fun cancelOrder(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: CancelOrderRequest,
    ): Response<CancelOrderResponse>

    /**
     * `POST /tpv/venues/{venueId}/orders/{orderId}/service-charges` →
     * `orderTableController.applyServiceCharge` (`tpv.routes.ts:3790`). Aplica
     * un cobro por servicio del catálogo (propina automática por comensales,
     * descorche...) — SUMA al total, es ingreso gravable (no confundir con propina).
     */
    @POST("tpv/venues/{venueId}/orders/{orderId}/service-charges")
    suspend fun applyServiceCharge(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: ApplyServiceChargeRequest,
    ): Response<ApplyServiceChargeResponse>

    /**
     * `POST /tpv/venues/{venueId}/orders/{orderId}/discounts/apply` →
     * `discountController.applyPredefinedDiscount` (`tpv.routes.ts:4806`,
     * `checkPermission('discounts:apply')`). 🔴 El ejemplo del plan (Task 2
     * Step 4) usaba `orders/{orderId}/discounts` — esa ruta NO EXISTE; la
     * familia real vive bajo `discounts/{apply,manual,coupon,auto}` (ver KDoc
     * de `ApplyDiscountRequest`). Solo se expone `apply` (descuento
     * predefinido) — es el único caso de uso de Mesas.
     */
    @POST("tpv/venues/{venueId}/orders/{orderId}/discounts/apply")
    suspend fun applyDiscount(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: ApplyDiscountRequest,
    ): Response<ApplyDiscountResponse>

    /**
     * `GET /tpv/venues/{venueId}/orders/{orderId}/discounts/available` →
     * `discountController.getAvailableDiscounts` (`tpv.routes.ts:4713`,
     * `checkPermission('orders:read')`). Catálogo de descuentos elegibles para
     * ESTA cuenta (ya filtra los que no aplican y los ya aplicados) — lectura
     * pura, sin `checkFeatureAccess` (Fase 1, Task de completitud, 2026-08-03).
     */
    @GET("tpv/venues/{venueId}/orders/{orderId}/discounts/available")
    suspend fun getAvailableDiscounts(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
    ): Response<AvailableDiscountsResponse>

    /**
     * `DELETE /tpv/venues/{venueId}/orders/{orderId}/discounts/{discountId}` →
     * `discountController.removeDiscount` (`tpv.routes.ts:5073`, permiso
     * `discounts:apply`). Quita un descuento YA aplicado — SIEMPRE online, no
     * hay intent `REMOVE_DISCOUNT` en el contrato de 14 tipos de
     * `sync.mobile.service.ts`. Reusa [ApplyDiscountResponse]/[DiscountApplyResult]:
     * mismo shape `{ success, data: { amount, newOrderTotal }, message, error }`
     * que `applyDiscount` (`discount.tpv.controller.ts::removeDiscount`,
     * verificado 2026-08-06 — paridad Android, ver KDoc de
     * [com.jaac.avoqado_tpv.features.tables.data.TablesRepository.removeDiscount]).
     * 🔴 A diferencia de [applyDiscount], esta ruta NO tiene equivalente para
     * "quitar cargo por servicio" bajo `/tpv` (solo existe bajo `/mobile`,
     * fuera del alcance de este cliente por la regla dura del plan) — ver
     * KDoc de `TableCheckoutViewModel` sobre por qué "Quitar cargo" no existe.
     */
    @DELETE("tpv/venues/{venueId}/orders/{orderId}/discounts/{discountId}")
    suspend fun removeDiscount(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Path("discountId") discountId: String,
    ): Response<ApplyDiscountResponse>

    /**
     * `POST /tpv/venues/{venueId}/orders/{orderId}/comp` →
     * `orderController.compItems` (`tpv.routes.ts:4266`, permiso `orders:comp`).
     * `itemIds` vacío = cortesía de TODA la cuenta (tiene equivalente offline,
     * intent `COMP_ORDER`); `itemIds` no vacío = solo esas líneas — SIEMPRE
     * online, sin equivalente en el reducer de replay (ver KDoc de
     * [com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderRequest]).
     * Fase 1, Task de completitud, 2026-08-03.
     */
    @POST("tpv/venues/{venueId}/orders/{orderId}/comp")
    suspend fun compOrder(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: CompOrderRequest,
        @Header("X-Permission-Override") overrideToken: String? = null,
    ): Response<CompOrderResponse>

    /**
     * `GET /tpv/venues/{venueId}/service-charges` → `orderTableController.listServiceCharges`
     * (🆕 companion de lectura, Fase 3 2026-08-03 — [applyServiceCharge] arriba
     * existía sin caller, mismo hallazgo de `completeness-audit.md`; a
     * diferencia de [getAvailableDiscounts] esta ruta no existía server-side
     * antes de esta fase, ver KDoc de [com.jaac.avoqado_tpv.features.tables.data.api.dto.AvailableServiceChargesResponse]).
     * Catálogo del VENUE (activos), sin `checkFeatureAccess` — mismo criterio
     * de lectura pura que [getAvailableDiscounts].
     */
    @GET("tpv/venues/{venueId}/service-charges")
    suspend fun getServiceCharges(@Path("venueId") venueId: String): Response<AvailableServiceChargesResponse>

    /**
     * `DELETE /tpv/venues/{venueId}/orders/{orderId}/service-charges/{orderServiceChargeId}` →
     * `orderTableController.removeServiceCharge` (`tpv.routes.ts`, permiso
     * `orders:update` + `checkTableOwnership('order')`). Quita un cobro por
     * servicio YA aplicado — cierra el ÚLTIMO hueco de paridad con Android
     * (`paridad-android-tpv.md`, Hallazgo #4, 2026-08-06; avoqado-server
     * commit `a0470a74`, espejo BYTE-IDÉNTICO de la cadena `/mobile`
     * equivalente). SIEMPRE online — no hay intent `REMOVE_SERVICE_CHARGE` en
     * el contrato de 14 tipos, ver KDoc de
     * [com.jaac.avoqado_tpv.features.tables.data.TablesRepository.removeServiceCharge].
     * Reusa [ApplyServiceChargeResponse]/[com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderTotals]:
     * el servicio (`service-charge.mobile.service.ts::removeServiceCharge`)
     * devuelve el MISMO `recalculateOrderTotals` que `applyServiceCharge` —
     * idéntico shape `{ success, data: { subtotal, discountAmount,
     * serviceChargeAmount, total, version } }`.
     */
    @DELETE("tpv/venues/{venueId}/orders/{orderId}/service-charges/{orderServiceChargeId}")
    suspend fun removeServiceCharge(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Path("orderServiceChargeId") orderServiceChargeId: String,
    ): Response<ApplyServiceChargeResponse>

    // ========== Personal (Fase 2 — picker de ASSIGN_ORDER) ==========

    /**
     * `GET /tpv/venues/{venueId}/staff/assignable` →
     * `timeEntryController.getAssignableStaff` (`tpv.routes.ts`, permiso
     * `orders:update` — el MISMO que exige `ASSIGN_ORDER`). Personal
     * CLOCKED_IN/ON_BREAK ahora mismo — fuente de
     * [com.jaac.avoqado_tpv.features.tables.presentation.AssignWaiterSheet].
     *
     * Fix 2 (2026-08-07): antes apuntaba a `time-entries/active`
     * (`tpv-time-entries:read`, MANAGER+), que dejaba a un WAITER reasignar
     * pero no ver a quién. Ver KDoc de [ActiveStaffResponse] para el detalle.
     */
    @GET("tpv/venues/{venueId}/staff/assignable")
    suspend fun getActiveStaff(@Path("venueId") venueId: String): Response<ActiveStaffResponse>

    // ========== Catálogo (Plan C, Task 7 — TableMenuScreen) ==========

    /**
     * `GET /tpv/venues/{venueId}/products` → `menuTpvController.getProducts`
     * (`tpv.routes.ts`, `checkPermission('menu:read')`, sin `checkFeatureAccess` —
     * el menú es capacidad core). Reexport verbatim del handler de dashboard:
     * `{ message, data, correlationId }`.
     */
    @GET("tpv/venues/{venueId}/products")
    suspend fun getProducts(@Path("venueId") venueId: String): Response<ProductsCatalogResponse>

    /**
     * `GET /tpv/venues/{venueId}/categories` → `menuTpvController.getCategories`.
     * 🔴 Arreglo PLANO, NO el sobre `{ success, data }` — ver KDoc del controller.
     */
    @GET("tpv/venues/{venueId}/categories")
    suspend fun getCategories(@Path("venueId") venueId: String): Response<List<CategoryCatalogDto>>

    // ========== Offline-first sync ==========

    /**
     * `POST /tpv/venues/{venueId}/sync/intents` → `syncTpvController.syncIntents`
     * (`tpv.routes.ts:3714`) — reexport BYTE-IDÉNTICO del reducer de `/mobile`
     * (`sync.mobile.service.ts`). Replay del outbox: batch FIFO por
     * dispositivo, un ack por intent. El gating de TABLE_SERVICE y la
     * propiedad de mesa se evalúan POR INTENT dentro del reducer — por eso
     * esta ruta NO lleva `checkFeatureAccess` a nivel de Express (rechazarla
     * ahí tumbaría un batch entero por un solo intent de mesa).
     */
    @POST("tpv/venues/{venueId}/sync/intents")
    suspend fun syncIntents(
        @Path("venueId") venueId: String,
        @Body body: SyncIntentsRequest,
    ): Response<SyncIntentsResponse>
}
