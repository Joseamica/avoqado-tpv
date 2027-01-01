package com.jaac.avoqado_tpv.features.tables.data.api.dto

import com.google.gson.annotations.SerializedName

/**
 * Una línea de ronda a agregar — espejo de `addOrderItemsSchema.body.items[]`
 * (`avoqado-server src/schemas/tpv.schema.ts:314`).
 *
 * Verificado 2026-07-28: el schema del server NO tiene `productId` nullable
 * (líneas de monto libre / `customName`+`customUnitPriceCents` que sí soporta
 * `order.tpv.service.ts::addItemsToOrder` a nivel de servicio) — el Zod exige
 * `productId` como CUID. Tampoco tiene `course`/`isCortesia`/`cortesiaReason`/
 * `seat` (esos SÍ existen en `avoqado-android`'s `AddOrderItemRequest`, que
 * apunta a `/mobile`, con su propio schema). Este DTO se queda con lo que
 * `addOrderItemsSchema` REALMENTE acepta hoy — mandar un campo extra no truena
 * (Express ignora lo no validado por Zod salvo `strict()`), pero no hay que
 * asumir que el server lo usa.
 */
data class AddOrderItemRequest(
    val productId: String,
    val quantity: Int,
    /** Venta por peso: obligatorio si el producto es `soldByWeight`. */
    val weightQuantity: Double? = null,
    val notes: String? = null,
    val modifierIds: List<String>? = null,
    /**
     * Llave de idempotencia POR LÍNEA — [TablesRepository.addItems][com.jaac.avoqado_tpv.features.tables.data.TablesRepository.addItems]
     * la inyecta ANTES del primer intento (`sync:<intentId>:<idx>`, mismo
     * formato que el fallback de `applyAddItems` en
     * `avoqado-server/src/services/mobile/sync.mobile.service.ts`) para que el
     * mismo `externalId` viaje tanto en el intento online como en el intent
     * que se reproduce si la respuesta se pierde (DROP_RESPONSE) — el server
     * dedupea por `externalId` (`findFirst` → UPDATE en vez de duplicar).
     *
     * `addOrderItemsSchema` (`avoqado-server/src/schemas/tpv.schema.ts`) ya lo acepta también en la ruta ONLINE.
     */
    val externalId: String? = null,
    /**
     * «Se cobra el precio que vio el cliente» (hz:nube0000:na9926fa): lo que mostró la terminal al tocar el producto, en CENTAVOS y sin
     * extras; cada extra, por unidad y una sola vez aunque se repita; y [catalogAt], la hora del SERVIDOR de ese menú, para que compruebe
     * que ese precio fue real. Un SERVIDOR que no los conoce los ignora y cobra el de hoy.
     */
    val displayedUnitPrice: Int? = null,
    val displayedModifierPrices: Map<String, Int>? = null,
    val catalogAt: String? = null,
    /** El descuento que la terminal le puso solo (hz:2eb4740a:D13). Los precios de arriba siguen completos: la rebaja la calcula el SERVIDOR. */
    @SerializedName("autoDiscount") val autoDiscount: AutoDiscountRequest? = null,
    /** hz:2eb4740a:D14: cuándo se agregó, lleve o no descuento, y los automáticos que se le quitaron, si hay. Como se guardaron al tocar. */
    @SerializedName("addedAt") val addedAt: String? = null,
    @SerializedName("removedAutoDiscounts") val removedAutoDiscounts: List<String>? = null,
)

/** La [firma] de la regla, tal como la mandó el SERVIDOR, y su hora al agregar el producto (ISO-8601): con eso comprueba que sí le tocaba. */
data class AutoDiscountRequest(
    @SerializedName("firma") val firma: String,
    @SerializedName("addedAt") val addedAt: String,
)

/**
 * `PATCH /tpv/venues/{venueId}/orders/{orderId}/items` (`orderController.addItemsToOrder`).
 * 🔴 Es PATCH, no POST — el ejemplo del plan (Task 2 Step 4) decía `@POST`; la
 * ruta real registrada en `tpv.routes.ts:3908` es `router.patch(...)`.
 */
data class AddItemsRequest(
    val items: List<AddOrderItemRequest>,
    val version: Int,
)
