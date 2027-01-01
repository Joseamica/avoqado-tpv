package com.jaac.avoqado_tpv.features.ordering.data.repository

import com.jaac.avoqado_tpv.features.ordering.data.api.CustomerApiService
import com.jaac.avoqado_tpv.features.ordering.data.api.OrderApiService
import com.jaac.avoqado_tpv.features.ordering.data.dto.AddCustomerToOrderRequest
import com.jaac.avoqado_tpv.features.ordering.data.dto.ApplyDiscountRequest
import com.jaac.avoqado_tpv.features.ordering.data.dto.CompItemsRequest
import com.jaac.avoqado_tpv.features.ordering.data.dto.CreateAndAddCustomerRequest
import com.jaac.avoqado_tpv.features.ordering.data.dto.CreateOrderRequest
import com.jaac.avoqado_tpv.features.ordering.data.dto.TpvCreateOrderWithItemsItemDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.TpvCreateOrderWithItemsRequest as TpvCreateOrderWithItemsRequestDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.UpdateGuestRequest
import com.jaac.avoqado_tpv.features.ordering.data.dto.VoidItemsRequest
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toOrder
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toOrderCustomers
import com.jaac.avoqado_tpv.core.data.local.mappers.toEntity
import com.jaac.avoqado_tpv.core.data.local.mappers.toEntities
import com.jaac.avoqado_tpv.features.ordering.domain.AddOrderItemRequest
import com.jaac.avoqado_tpv.features.ordering.domain.ConflictException
import com.jaac.avoqado_tpv.features.ordering.domain.PermanentSyncException
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderCustomer
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.OrderStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AutoDiscountRequest
import com.jaac.avoqado_tpv.features.tables.domain.PreciosCambiaronException
import com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Order repository implementation.
 *
 * Handles order operations via REST API.
 * Implements only getOrder() for now - other methods will be added as needed.
 */
@Singleton
class OrderRepositoryImpl @Inject constructor(
    private val apiService: OrderApiService,
    private val customerApiService: CustomerApiService,
    private val draftOrderDao: com.jaac.avoqado_tpv.core.data.local.dao.DraftOrderDao,
    private val draftOrderItemDao: com.jaac.avoqado_tpv.core.data.local.dao.DraftOrderItemDao,
    /** hz:ec8ddb18:D3: la misma API, sin que OkHttp repita el envío por su cuenta (`NetworkModule.clienteDeCobroConSaldo`). */
    private val apiDeUnSoloEnvio: OrderApiService = apiService,
) : OrderRepository {

    /**
     * Get order by ID.
     *
     * Backend: GET /tpv/venues/{venueId}/orders/{orderId}
     */
    override suspend fun getOrder(
        venueId: String,
        orderId: String
    ): Result<Order> {
        return try {
            val response = apiService.getOrder(venueId, orderId)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    Result.success(body.data.toOrder())
                } else {
                    Result.failure(Exception("Failed to fetch order"))
                }
            } else {
                val errorMessage = when (response.code()) {
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permisos para ver esta cuenta."
                    404 -> "Cuenta no encontrada."
                    else -> "Error al obtener la cuenta: ${response.code()}"
                }
                Timber.e("getOrder failed: $errorMessage")
                // D23: la cola relee la cuenta para quitar un renglón; si ya no existe, la suelta (como al quitar o agregar).
                if (response.code() == 404) Result.failure(PermanentSyncException(httpCode = 404, message = errorMessage))
                else Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in getOrder")
            Result.failure(e)
        }
    }

    /**
     * Get order by table ID.
     *
     * NOT IMPLEMENTED - Will be added when needed.
     */
    override suspend fun getOrderByTable(
        venueId: String,
        tableId: String
    ): Result<Order?> {
        return Result.failure(NotImplementedError("getOrderByTable not implemented yet"))
    }

    /**
     * Get all open orders for venue.
     *
     * Backend: GET /tpv/venues/{venueId}/orders
     *
     * Returns orders with paymentStatus IN ['PENDING', 'PARTIAL'].
     * Backend automatically filters - status parameter ignored for now.
     */
    override suspend fun getOrders(
        venueId: String,
        status: OrderStatus?
    ): Result<List<Order>> {
        return try {
            Timber.d("📋 [OrderList] Fetching orders for venueId=$venueId")

            // Include pay-later orders (orders with customers linked)
            val response = apiService.getOrders(
                venueId = venueId,
                includePayLater = true
            )

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val orders = body.data.map { it.toOrder() }
                    Timber.i("✅ [OrderList] Loaded ${orders.size} orders from backend")
                    Result.success(orders)
                } else {
                    Timber.e("❌ [OrderList] Invalid response body")
                    Result.failure(Exception("Invalid response from server"))
                }
            } else {
                val errorMessage = when (response.code()) {
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al obtener órdenes: ${response.code()}"
                }
                Timber.e("❌ [OrderList] Failed: $errorMessage")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [OrderList] Exception fetching orders")
            
            // Map technical exceptions to user-friendly messages
            val userFriendlyError = when (e) {
                is java.net.UnknownHostException, 
                is java.net.ConnectException -> Exception("Sin conexión a internet. Verifica tu red.")
                is java.net.SocketTimeoutException -> Exception("El servidor tardó demasiado en responder.")
                else -> e
            }
            
            Result.failure(userFriendlyError)
        }
    }

    /**
     * Create new order.
     *
     * Backend: POST /tpv/venues/{venueId}/orders
     *
     * Backend generates:
     * - orderId (CUID format like "cmi1yg8mw00ad9kti6j7jy7f8")
     * - orderNumber (sequential like "ORD-0001234")
     */
    override suspend fun createOrder(
        venueId: String,
        tableId: String?,
        covers: Int,
        waiterId: String?,
        orderType: OrderType,
        skipCaching: Boolean,
        source: String,
        externalId: String?
    ): Result<Order> {
        return try {
            val request = CreateOrderRequest(
                tableId = tableId,
                covers = covers,
                waiterId = waiterId,
                orderType = when (orderType) {
                    OrderType.DINE_IN -> "DINE_IN"
                    OrderType.TAKEOUT -> "TAKEOUT"
                    OrderType.DELIVERY -> "DELIVERY"
                    OrderType.PICKUP -> "PICKUP"
                },
                source = source,  // TPV, KIOSK, QR, WEB, etc.
                externalId = externalId
            )

            // 🔍 [DIAGNOSTIC] Log venueId used to create order
            Timber.i("🔍 [Order] Creating for venueId=$venueId | type=$orderType | table=$tableId")

            val response = apiService.createOrder(venueId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ Order created | id=${order.id} | number=${order.orderNumber}")

                    // 💾 Cache order in local DB so PaymentViewModel can find it
                    // 🔄 [SYNC-FIX] Skip caching when called by OrderSyncCoordinator (prevents race condition)
                    if (!skipCaching) {
                        withContext(Dispatchers.IO) {
                            try {
                                Timber.d("💾 [Cache] Caching backend order to local DB | id=${order.id} | items=${order.items.size}")

                                // Convert order to entity
                                val draftOrderEntity = order.toEntity(
                                    syncStatus = com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderEntity.SYNC_STATUS_SYNCED,
                                    isServerCreated = true
                                )

                                // Preserve local line positions to keep UI order stable
                                val existingItems = draftOrderItemDao.getAllItemsByOrder(order.id)
                                val localLinePositions = existingItems.associate { it.id to it.linePosition }

                                // Convert items to entities
                                val draftItemEntities = order.items.toEntities(
                                    syncStatus = com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderItemEntity.SYNC_STATUS_SYNCED,
                                    isServerCreated = true
                                ).map { item ->
                                    val localLinePosition = localLinePositions[item.id]
                                    if (localLinePosition != null) {
                                        item.copy(linePosition = localLinePosition)
                                    } else {
                                        item
                                    }
                                }

                                // Insert order first (parent)
                                draftOrderDao.insert(draftOrderEntity)

                                // Then insert items (children)
                                draftItemEntities.forEach { item ->
                                    draftOrderItemDao.insert(item)
                                }

                                Timber.i("✅ [Cache] Backend order cached successfully | id=${order.id}")
                            } catch (e: Exception) {
                                Timber.e(e, "❌ [Cache] Failed to cache backend order: ${order.id}")
                            }
                        }
                    } else {
                        Timber.d("⏭️ [Cache] Skipping order caching (sync coordinator will handle it)")
                    }

                    Result.success(order)
                } else {
                    val errorMsg = "Failed to create order: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                val errorMessage = when (response.code()) {
                    400 -> "Solicitud inválida. Verifica los datos de la cuenta."
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para crear órdenes. Contacta a tu administrador."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al crear la cuenta: ${response.code()}"
                }
                Timber.e("createOrder failed: $errorMessage")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in createOrder")
            Result.failure(e)
        }
    }

    override suspend fun createOrderWithItems(
        venueId: String,
        request: TpvCreateOrderWithItemsRequest,
        overrideToken: String?,
    ): Result<Order> {
        return try {
            val dto = TpvCreateOrderWithItemsRequestDto(
                items = request.items.map { item ->
                    TpvCreateOrderWithItemsItemDto(
                        productId = item.productId,
                        name = item.name,
                        quantity = item.quantity,
                        unitPrice = item.unitPrice?.toDouble(),
                        modifierIds = item.modifierIds,
                        notes = item.notes,
                        isCortesia = item.isCortesia,
                        cortesiaReason = item.cortesiaReason,
                        itemDiscountId = item.itemDiscountId,
                        displayedUnitPrice = item.displayedUnitPrice,
                        displayedModifierPrices = item.displayedModifierPrices,
                        catalogAt = item.catalogAt,
                        autoDiscount = item.automatico?.let { AutoDiscountRequest(it.firma, it.agregadoEn) },
                        addedAt = item.agregadoEn,
                        removedAutoDiscounts = item.quitados,
                    )
                },
                staffId = request.staffId,
                orderType = when (request.orderType) {
                    OrderType.DINE_IN -> "DINE_IN"
                    OrderType.TAKEOUT -> "TAKEOUT"
                    OrderType.DELIVERY -> "DELIVERY"
                    OrderType.PICKUP -> "PICKUP"
                },
                source = request.source,
                tableId = request.tableId,
                customerId = request.customerId,
                discount = request.discount.toDouble(),
                orderDiscountId = request.orderDiscountId,
                couponCode = request.couponCode,
                taxAmount = request.taxAmount.toDouble(),
                tip = request.tip.toDouble(),
                subtotal = request.subtotal.toDouble(),
                total = request.total.toDouble(),
                note = request.note,
                externalId = request.externalId,
                autorizacionDelDescuento = request.autorizacionDelDescuento,
                payLater = request.payLater,
                referralCode = request.referralCode,
            )

            // «Pagar después» sale UNA vez: un segundo envío que OkHttp hace solo puede traer un «no» de una cuenta que el primero sí creó.
            val api = if (request.payLater == true) apiDeUnSoloEnvio else apiService
            val response = api.createOrderWithItems(venueId, dto, overrideToken)
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ [Checkout] Created order with items | id=${order.id} | total=${order.total}")
                    withContext(Dispatchers.IO) {
                        try {
                            Timber.d("💾 [Cache] Caching checkout order to local DB | id=${order.id} | items=${order.items.size}")

                            val draftOrderEntity = order.toEntity(
                                syncStatus = com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderEntity.SYNC_STATUS_SYNCED,
                                isServerCreated = true
                            )
                            val draftItemEntities = order.items.toEntities(
                                syncStatus = com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderItemEntity.SYNC_STATUS_SYNCED,
                                isServerCreated = true
                            )

                            draftOrderDao.insert(draftOrderEntity)
                            draftItemEntities.forEach { item ->
                                draftOrderItemDao.insert(item)
                            }
                        } catch (cacheError: Exception) {
                            Timber.e(cacheError, "❌ [Cache] Failed to cache checkout order: ${order.id}")
                        }
                    }
                    Result.success(order)
                } else {
                    Result.failure(Exception("Invalid response from server"))
                }
            } else {
                // 403 de permiso: el VM decide si pide el PIN de un gerente y reintenta (una vez).
                val cuerpo = response.errorBody()?.string() // se lee UNA vez: el cupón (400) usa el mismo cuerpo
                // 4d (Codex código r1 #4): el SERVIDOR no aceptó el PIN del gerente para el descuento a mano o el cupón (el gerente
                // ya no está activo, ya se usó, o es de otra venta o importe). La cajera lee ESE motivo, no «sin permiso para crear».
                if (response.code() == 403 && codigoDelRechazo(cuerpo) == "DESCUENTO_DE_CUENTA_SIN_AUTORIZACION") {
                    return Result.failure(
                        com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException(
                            required = null,
                            overridable = false,
                            texto = mensajeDelCuponRechazado(cuerpo) ?: "El código del gerente no cubre este descuento. Toca Cobrar otra vez.",
                        ),
                    )
                }
                com.jaac.avoqado_tpv.core.data.network.permisoRequeridoDe(
                    response.code(), cuerpo, "No tienes permiso para crear órdenes.",
                )?.let { return Result.failure(it) }
                // hz:2790c379:D3: el dueño cambió un precio. No creó nada: la caja pone los de hoy en la cuenta y la cajera ve el total nuevo.
                if (response.code() == 409 && codigoDelRechazo(cuerpo) == "ORDER_PRICE_CHANGED") {
                    preciosQueCambiaron(cuerpo).takeIf { it.isNotEmpty() }?.let { return Result.failure(PreciosCambiaronException(it)) }
                }
                val errorMessage = when (response.code()) {
                    // D5: con cupón, la razón del SERVIDOR ya viene para la cajera (venció, se agotó, este cliente ya lo usó, cambió de valor).
                    // D1: con un descuento del catálogo sólo pasa el aviso de que cambió (el resto viene en inglés o no es para ella).
                    // hz:a66e7173:D8: con `code` EXTRAS_FUERA_DE_REGLA el SERVIDOR dice qué extra no cumple el límite de su grupo.
                    // hz:2eb4740a:D13: con AUTO_DISCOUNT_INVALIDO, que quite el descuento que no pudo comprobar.
                    400 -> when {
                        codigoDelRechazo(cuerpo) in setOf("EXTRAS_FUERA_DE_REGLA", "AUTO_DISCOUNT_INVALIDO") -> mensajeDelCuponRechazado(cuerpo)
                        request.couponCode != null -> mensajeDelCuponRechazado(cuerpo)
                        request.orderDiscountId != null -> mensajeDelCuponRechazado(cuerpo)?.takeIf { it.startsWith("El descuento «") }
                        else -> null
                    } ?: "No se pudo crear la cuenta. Verifica descuentos, cortesías o totales."
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para crear órdenes."
                    404 -> "Producto, descuento o staff no encontrado."
                    else -> "Error al crear la cuenta: ${response.code()}"
                }
                Timber.e("❌ [Checkout] createOrderWithItems failed: $errorMessage")
                // Tipado para que «Cobrar» distinga «el servidor no contestó» (502-504, 520-527: se guarda la venta local) de un
                // rechazo real (4xx). El texto que ve el cajero es el de siempre: viaja en `userMessage`.
                Result.failure(
                    com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError(
                        code = response.code(),
                        errorMessage = errorMessage,
                        customUserMessage = errorMessage,
                    ),
                )
            }
        } catch (e: java.io.IOException) {
            // Sin red, conexión rechazada, socket cortado o tiempo agotado: de la orden no se sabe nada.
            Timber.e(e, "❌ [Checkout] Network failure in createOrderWithItems")
            Result.failure(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(e))
        } catch (e: Exception) {
            Timber.e(e, "❌ [Checkout] Exception in createOrderWithItems")
            Result.failure(e)
        }
    }

    /**
     * Add items to existing order.
     *
     * Backend: PATCH /tpv/venues/{venueId}/orders/{orderId}/items
     *
     * **Optimistic Concurrency Control:**
     * - Sends current version in request body
     * - Backend checks version matches
     * - If mismatch (409 Conflict), caller must refetch and retry
     * - Backend increments version on success
     */
    override suspend fun addItemsToOrder(
        venueId: String,
        orderId: String,
        items: List<AddOrderItemRequest>,
        currentVersion: Int,
        skipCaching: Boolean
    ): Result<Order> {
        return try {
            // Convert domain AddOrderItemRequest to DTO AddItemDto
            val itemDtos = items.map { item ->
                com.jaac.avoqado_tpv.features.ordering.data.dto.AddItemDto(
                    productId = item.productId,
                    quantity = item.quantity,
                    notes = item.notes,
                    modifierIds = item.modifierIds,
                    externalId = item.externalId
                )
            }

            val request = com.jaac.avoqado_tpv.features.ordering.data.dto.AddItemsRequest(
                items = itemDtos,
                version = currentVersion
            )

            // 🔍 [DIAGNOSTIC] Log request details for backend validation
            Timber.i("🔍 [addItemsToOrder] venueId=$venueId | orderId=$orderId | version=$currentVersion | itemCount=${items.size}")
            items.forEachIndexed { index, item ->
                Timber.d("   [$index] productId=${item.productId} | qty=${item.quantity} | notes=${item.notes} | modifierIds=${item.modifierIds}")
            }

            val response = apiService.addItemsToOrder(venueId, orderId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ Items added successfully | newVersion=${order.version} | itemCount=${order.items.size}")

                    // Log modifier counts in response
                    order.items.forEach { item ->
                        if (item.modifiers.isNotEmpty()) {
                            Timber.d("  📦 [RESPONSE] OrderItem ${item.productName} has ${item.modifiers.size} modifiers")
                            item.modifiers.forEach { modifier ->
                                Timber.d("     - ${modifier.name}: \$${modifier.priceAdjustment}")
                            }
                        }
                    }

                    // 💾 Update order in local DB so PaymentViewModel can find it with items
                    // 🔄 [SYNC-FIX] Only cache if not skipped (prevents race with OrderSyncCoordinator)
                    if (!skipCaching) {
                        withContext(Dispatchers.IO) {
                            try {
                                Timber.d("💾 [Cache] Updating backend order in local DB | id=${order.id} | items=${order.items.size}")

                                // Convert order to entity
                                val draftOrderEntity = order.toEntity(
                                    syncStatus = com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderEntity.SYNC_STATUS_SYNCED,
                                    isServerCreated = true
                                )

                                // Convert items to entities
                                val draftItemEntities = order.items.toEntities(
                                    syncStatus = com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderItemEntity.SYNC_STATUS_SYNCED,
                                    isServerCreated = true
                                )

                                // Insert order first (parent)
                                draftOrderDao.insert(draftOrderEntity)

                                // Then insert items (children)
                                draftItemEntities.forEach { item ->
                                    draftOrderItemDao.insert(item)
                                }

                                Timber.i("✅ [Cache] Backend order updated in local DB | id=${order.id}")
                            } catch (e: Exception) {
                                Timber.e(e, "❌ [Cache] Failed to update backend order: ${order.id}")
                            }
                        }
                    } else {
                        Timber.d("⏭️ [Cache] Skipping caching (sync coordinator will handle it)")
                    }

                    Result.success(order)
                } else {
                    val errorMsg = "Failed to add items: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                if (response.code() == 409) {
                    Timber.w("⚠️ Version conflict - order was modified by another terminal")
                    Result.failure(ConflictException(serverVersion = "unknown", message = "La cuenta fue modificada por otra terminal."))
                } else {
                    val code = response.code()
                    val errorMessage = when (code) {
                        400 -> "No se pudo agregar al pedido: ya está pagado/cerrado o los datos no son válidos."
                        401 -> "No autorizado. Por favor inicia sesión nuevamente."
                        403 -> "No tienes permiso para modificar esta cuenta."
                        404 -> "Cuenta no encontrada."
                        500 -> "Error del servidor. Por favor intenta nuevamente."
                        else -> "Error al agregar productos: $code"
                    }
                    Timber.e("addItemsToOrder failed: $errorMessage (HTTP $code)")
                    // Permanent client errors (paid/closed order, forbidden, not found,
                    // unprocessable) can NEVER succeed on retry — surface them so the sync
                    // coordinator drops the queued op instead of looping forever. 401 and
                    // 5xx stay retryable (re-auth / transient server issues).
                    if (code == 400 || code == 403 || code == 404 || code == 422) {
                        Result.failure(PermanentSyncException(httpCode = code, message = errorMessage))
                    } else {
                        Result.failure(Exception(errorMessage))
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in addItemsToOrder")
            Result.failure(e)
        }
    }

    /**
     * Remove item from order.
     *
     * Backend: DELETE /tpv/venues/{venueId}/orders/{orderId}/items/{itemId}?version={version}
     */
    override suspend fun removeOrderItem(
        venueId: String,
        orderId: String,
        orderItemId: String,
        currentVersion: Int
    ): Result<Order> {
        return try {
            Timber.d("🗑️ Removing item from order | orderId=$orderId | itemId=$orderItemId | version=$currentVersion")

            val response = apiService.removeOrderItem(venueId, orderId, orderItemId, currentVersion)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ Item removed successfully | newVersion=${order.version} | itemCount=${order.items.size}")
                    Result.success(order)
                } else {
                    val errorMsg = "Failed to remove item: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                if (response.code() == 409) {
                    Timber.w("⚠️ Version conflict - order was modified by another terminal")
                    Result.failure(ConflictException(serverVersion = "unknown", message = "La cuenta fue modificada por otra terminal."))
                } else {
                    val code = response.code()
                    val errorMessage = when (code) {
                        400 -> textoDelRechazo(response, "La cuenta ya está pagada y no puede modificarse.")
                        401 -> "No autorizado. Por favor inicia sesión nuevamente."
                        403 -> "No tienes permiso para quitar productos."
                        404 -> "Cuenta o producto no encontrado."
                        500 -> "Error del servidor. Por favor intenta nuevamente."
                        else -> "Error al quitar el producto: $code"
                    }
                    Timber.e("removeOrderItem failed: $errorMessage (HTTP $code)")
                    // Same as addItemsToOrder: a permanent 4xx will never succeed on retry.
                    if (code == 400 || code == 403 || code == 404 || code == 422) {
                        Result.failure(PermanentSyncException(httpCode = code, message = errorMessage))
                    } else {
                        Result.failure(Exception(errorMessage))
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in removeOrderItem")
            Result.failure(e)
        }
    }

    /**
     * Update order item quantity.
     *
     * NOT IMPLEMENTED - Will be added when needed.
     */
    override suspend fun updateOrderItemQuantity(
        venueId: String,
        orderId: String,
        orderItemId: String,
        newQuantity: Int,
        currentVersion: Int
    ): Result<Order> {
        return Result.failure(NotImplementedError("updateOrderItemQuantity not implemented yet"))
    }

    /**
     * Send order to kitchen.
     *
     * NOT IMPLEMENTED - Will be added when needed.
     */
    override suspend fun sendToKitchen(
        venueId: String,
        orderId: String,
        currentVersion: Int
    ): Result<Order> {
        return Result.failure(NotImplementedError("sendToKitchen not implemented yet"))
    }

    /**
     * Update order status.
     *
     * NOT IMPLEMENTED - Will be added when needed.
     */
    override suspend fun updateOrderStatus(
        venueId: String,
        orderId: String,
        newStatus: OrderStatus,
        currentVersion: Int
    ): Result<Order> {
        return Result.failure(NotImplementedError("updateOrderStatus not implemented yet"))
    }

    /**
     * Update guest information on order.
     *
     * Backend: PATCH /tpv/venues/{venueId}/orders/{orderId}/guest
     */
    override suspend fun updateGuest(
        venueId: String,
        orderId: String,
        covers: Int?,
        customerName: String?,
        customerPhone: String?,
        specialRequests: String?,
        customerId: String?
    ): Result<Order> {
        return try {
            val request = UpdateGuestRequest(
                covers = covers,
                customerName = customerName,
                customerPhone = customerPhone,
                specialRequests = specialRequests,
                customerId = customerId
            )

            Timber.d("👥 Updating guest info | orderId=$orderId | covers=$covers")

            val response = apiService.updateGuest(venueId, orderId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ Guest info updated successfully")
                    Result.success(order)
                } else {
                    val errorMsg = "Failed to update guest info: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                val errorMessage = when (response.code()) {
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para modificar esta cuenta."
                    404 -> "Cuenta no encontrada."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al actualizar información del cliente: ${response.code()}"
                }
                Timber.e("updateGuest failed: $errorMessage (HTTP ${response.code()})")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in updateGuest")
            Result.failure(e)
        }
    }

    /**
     * Comp items or entire order.
     *
     * Backend: POST /tpv/venues/{venueId}/orders/{orderId}/comp
     */
    override suspend fun compItems(
        venueId: String,
        orderId: String,
        itemIds: List<String>,
        reason: String,
        staffId: String,
        notes: String?
    ): Result<Order> {
        return try {
            val request = CompItemsRequest(
                itemIds = itemIds,
                reason = reason,
                staffId = staffId,
                notes = notes
            )

            val compType = if (itemIds.isEmpty()) "entire order" else "${itemIds.size} items"
            Timber.d("🎁 Comping $compType | orderId=$orderId | reason=$reason")

            val response = apiService.compItems(venueId, orderId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ Items comped successfully | discountAmount=${order.discountAmount}")
                    Result.success(order)
                } else {
                    val errorMsg = "Failed to comp items: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                val errorMessage = when (response.code()) {
                    400 -> textoDelRechazo(response, "La cuenta ya está pagada y no puede modificarse.")
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para aplicar cortesías. Contacta a tu administrador."
                    404 -> "Cuenta no encontrada."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al aplicar cortesía: ${response.code()}"
                }
                Timber.e("compItems failed: $errorMessage (HTTP ${response.code()})")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in compItems")
            Result.failure(e)
        }
    }

    /**
     * Void specific items from order.
     *
     * Backend: POST /tpv/venues/{venueId}/orders/{orderId}/void
     */
    override suspend fun voidItems(
        venueId: String,
        orderId: String,
        itemIds: List<String>,
        reason: String,
        staffId: String,
        currentVersion: Int
    ): Result<Order> {
        return try {
            val request = VoidItemsRequest(
                itemIds = itemIds,
                reason = reason,
                staffId = staffId,
                expectedVersion = currentVersion
            )

            Timber.d("❌ Voiding ${itemIds.size} items | orderId=$orderId | reason=$reason | version=$currentVersion")

            val response = apiService.voidItems(venueId, orderId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ Items voided successfully | newVersion=${order.version} | itemCount=${order.items.size}")
                    Result.success(order)
                } else {
                    val errorMsg = "Failed to void items: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                if (response.code() == 409) {
                    Timber.w("⚠️ Version conflict - order was modified by another terminal")
                    Result.failure(ConflictException(serverVersion = "unknown", message = "La cuenta fue modificada por otra terminal."))
                } else {
                    val errorMessage = when (response.code()) {
                        400 -> textoDelRechazo(response, "La cuenta ya está pagada y no puede modificarse.")
                        401 -> "No autorizado. Por favor inicia sesión nuevamente."
                        403 -> "No tienes permiso para cancelar productos. Contacta a tu administrador."
                        404 -> "Cuenta no encontrada."
                        500 -> "Error del servidor. Por favor intenta nuevamente."
                        else -> "Error al cancelar productos: ${response.code()}"
                    }
                    Timber.e("voidItems failed: $errorMessage (HTTP ${response.code()})")
                    Result.failure(Exception(errorMessage))
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in voidItems")
            Result.failure(e)
        }
    }

    /**
     * Apply discount to order or specific items.
     *
     * Backend: POST /tpv/venues/{venueId}/orders/{orderId}/discount
     */
    override suspend fun applyDiscount(
        venueId: String,
        orderId: String,
        type: String,
        value: Double,
        staffId: String,
        reason: String?,
        itemIds: List<String>?,
        currentVersion: Int
    ): Result<Order> {
        return try {
            val request = ApplyDiscountRequest(
                type = type,
                value = value,
                reason = reason,
                staffId = staffId,
                itemIds = itemIds,
                expectedVersion = currentVersion
            )

            val discountType = if (type == "PERCENTAGE") "$value%" else "$$value"
            val scope = if (itemIds == null) "order" else "${itemIds.size} items"
            Timber.d("💰 Applying $discountType discount to $scope | orderId=$orderId | version=$currentVersion")

            val response = apiService.applyDiscount(venueId, orderId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val order = body.data.toOrder()
                    Timber.i("✅ Discount applied successfully | newVersion=${order.version} | discountAmount=${order.discountAmount}")
                    Result.success(order)
                } else {
                    val errorMsg = "Failed to apply discount: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                if (response.code() == 409) {
                    Timber.w("⚠️ Version conflict - order was modified by another terminal")
                    Result.failure(ConflictException(serverVersion = "unknown", message = "La cuenta fue modificada por otra terminal."))
                } else {
                    val errorMessage = when (response.code()) {
                        400 -> textoDelRechazo(response, "Descuento inválido. Verifica el valor ingresado.")
                        401 -> "No autorizado. Por favor inicia sesión nuevamente."
                        403 -> "No tienes permiso para aplicar descuentos. Contacta a tu administrador."
                        404 -> "Cuenta no encontrada."
                        500 -> "Error del servidor. Por favor intenta nuevamente."
                        else -> "Error al aplicar descuento: ${response.code()}"
                    }
                    Timber.e("applyDiscount failed: $errorMessage (HTTP ${response.code()})")
                    Result.failure(Exception(errorMessage))
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in applyDiscount")
            Result.failure(e)
        }
    }

    // ========================================================================
    // ORDER-CUSTOMER OPERATIONS (Multi-Customer per Order)
    // ========================================================================

    /**
     * Get all customers associated with an order.
     *
     * Backend: GET /tpv/venues/{venueId}/orders/{orderId}/customers
     */
    override suspend fun getOrderCustomers(
        venueId: String,
        orderId: String
    ): Result<List<OrderCustomer>> {
        return try {
            Timber.d("👥 Fetching customers for order | orderId=$orderId")

            val response = customerApiService.getOrderCustomers(venueId, orderId)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val orderCustomers = body.data.toOrderCustomers()
                    Timber.i("✅ Fetched ${orderCustomers.size} customers for order")
                    Result.success(orderCustomers)
                } else {
                    val errorMsg = "Failed to fetch order customers: Invalid response"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                val errorMessage = when (response.code()) {
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para ver esta cuenta."
                    404 -> "Cuenta no encontrada."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al obtener clientes: ${response.code()}"
                }
                Timber.e("getOrderCustomers failed: $errorMessage (HTTP ${response.code()})")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in getOrderCustomers")
            Result.failure(e)
        }
    }

    /**
     * Add an existing customer to an order.
     *
     * Backend: POST /tpv/venues/{venueId}/orders/{orderId}/customers
     */
    override suspend fun addCustomerToOrder(
        venueId: String,
        orderId: String,
        customerId: String
    ): Result<List<OrderCustomer>> {
        return try {
            Timber.d("➕ Adding customer to order | orderId=$orderId | customerId=$customerId")

            val request = AddCustomerToOrderRequest(customerId = customerId)
            val response = customerApiService.addCustomerToOrder(venueId, orderId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val orderCustomers = body.data.toOrderCustomers()
                    Timber.i("✅ Customer added successfully | total=${orderCustomers.size}")
                    Result.success(orderCustomers)
                } else {
                    val errorMsg = body?.message ?: "Failed to add customer to order"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                val errorMessage = when (response.code()) {
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para modificar esta cuenta."
                    404 -> "Cuenta o cliente no encontrado."
                    409 -> "Este cliente ya está agregado a la cuenta."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al agregar cliente: ${response.code()}"
                }
                Timber.e("addCustomerToOrder failed: $errorMessage (HTTP ${response.code()})")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in addCustomerToOrder")
            Result.failure(e)
        }
    }

    /**
     * Remove a customer from an order.
     *
     * Backend: DELETE /tpv/venues/{venueId}/orders/{orderId}/customers/{customerId}
     */
    override suspend fun removeCustomerFromOrder(
        venueId: String,
        orderId: String,
        customerId: String
    ): Result<List<OrderCustomer>> {
        return try {
            Timber.d("➖ Removing customer from order | orderId=$orderId | customerId=$customerId")

            val response = customerApiService.removeCustomerFromOrder(venueId, orderId, customerId)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val orderCustomers = body.data.toOrderCustomers()
                    Timber.i("✅ Customer removed successfully | remaining=${orderCustomers.size}")
                    Result.success(orderCustomers)
                } else {
                    val errorMsg = body?.message ?: "Failed to remove customer from order"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                val errorMessage = when (response.code()) {
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para modificar esta cuenta."
                    404 -> "Cuenta o cliente no encontrado."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al quitar cliente: ${response.code()}"
                }
                Timber.e("removeCustomerFromOrder failed: $errorMessage (HTTP ${response.code()})")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in removeCustomerFromOrder")
            Result.failure(e)
        }
    }

    /**
     * Create a new customer and add to order.
     *
     * Backend: POST /tpv/venues/{venueId}/orders/{orderId}/customers/create
     */
    override suspend fun createAndAddCustomerToOrder(
        venueId: String,
        orderId: String,
        firstName: String?,
        phone: String?,
        email: String?
    ): Result<List<OrderCustomer>> {
        return try {
            Timber.d("🆕 Creating and adding customer | orderId=$orderId | name=$firstName | phone=$phone | email=$email")

            val request = CreateAndAddCustomerRequest(
                firstName = firstName,
                phone = phone,
                email = email
            )
            val response = customerApiService.createAndAddCustomerToOrder(venueId, orderId, request)

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val orderCustomers = body.data.toOrderCustomers()
                    Timber.i("✅ Customer created and added | total=${orderCustomers.size}")
                    Result.success(orderCustomers)
                } else {
                    val errorMsg = body?.message ?: "Failed to create customer"
                    Timber.e(errorMsg)
                    Result.failure(Exception(errorMsg))
                }
            } else {
                val errorMessage = when (response.code()) {
                    400 -> "Se requiere al menos nombre, teléfono o correo."
                    401 -> "No autorizado. Por favor inicia sesión nuevamente."
                    403 -> "No tienes permiso para modificar esta cuenta."
                    404 -> "Cuenta no encontrada."
                    500 -> "Error del servidor. Por favor intenta nuevamente."
                    else -> "Error al crear cliente: ${response.code()}"
                }
                Timber.e("createAndAddCustomerToOrder failed: $errorMessage (HTTP ${response.code()})")
                Result.failure(Exception(errorMessage))
            }
        } catch (e: Exception) {
            Timber.e(e, "Exception in createAndAddCustomerToOrder")
            Result.failure(e)
        }
    }
}

/** La razón del rechazo de un cupón, tal como la escribió el SERVIDOR. Null si el cuerpo no es suyo (un intermediario). */
internal fun mensajeDelCuponRechazado(cuerpo: String?): String? = runCatching {
    textoDelCampo(cuerpo, "message")
}.getOrNull()?.takeIf { it.isNotBlank() }

/** El `code` de un error del SERVIDOR (`{ message, code, details }`), o `null`. */
private fun codigoDelRechazo(cuerpo: String?): String? = runCatching { textoDelCampo(cuerpo, "code") }.getOrNull()

/** `details.priceChanges` de un 409 `ORDER_PRICE_CHANGED`. Lo que no se entienda no cuenta. */
private fun preciosQueCambiaron(cuerpo: String?): List<CambioDePrecio> = runCatching {
    val detalles = com.google.gson.JsonParser.parseString(cuerpo).asJsonObject.getAsJsonObject("details")
    com.google.gson.Gson().fromJson(detalles["priceChanges"], Array<CambioDePrecio?>::class.java).filterNotNull()
}.getOrDefault(emptyList())

/**
 * Sólo un texto de un JSON válido: un `false`, un número, una lista (Codex D8 r1 #1) o un JSON que Gson aceptaría por tolerante
 * (`NaN`, palabras sin comillas: r2) no se le enseñan a la cajera.
 */
private fun textoDelCampo(cuerpo: String?, campo: String): String? =
    com.google.gson.GsonBuilder().setStrictness(com.google.gson.Strictness.STRICT).create()
        .fromJson(cuerpo, com.google.gson.JsonObject::class.java)?.get(campo)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

/**
 * D20: con un 400 al quitar, anular, dar cortesía o descontar, la cajera lee el motivo del SERVIDOR («Esta cuenta ya está pagada…
 * usa Reembolso.»): el `message` de un error, o el `error` de un `{ success: false }` (los descuentos). Si viene en inglés (el
 * SERVIDOR de antes de D18 y las validaciones de siempre de esas rutas), vacío o de un intermediario, el texto de siempre
 * ([respaldo]). Un cuerpo que no se deja leer tampoco cambia el 400 en otra falla.
 */
internal fun textoDelRechazo(respuesta: retrofit2.Response<*>, respaldo: String): String = runCatching {
    val cuerpo = com.google.gson.Gson().fromJson(respuesta.errorBody()?.string(), com.google.gson.JsonObject::class.java)
    listOf("message", "error").firstNotNullOfOrNull { llave ->
        cuerpo?.get(llave)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
    }
}.getOrNull()?.takeUnless { mensaje -> RECHAZOS_EN_INGLES.any { mensaje.startsWith(it) } } ?: respaldo

// ponytail: lista cerrada de los 400 en inglés de esas rutas (`order.tpv.service.ts` y `discountEngine.applyManualDiscount`);
// uno nuevo en inglés se agrega aquí.
private val RECHAZOS_EN_INGLES = listOf(
    "Cannot ", "No items found", "Some item IDs", "Order was modified", "Percentage discount", "Percentage must", "Fixed discount",
)
