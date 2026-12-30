package com.jaac.avoqado_tpv.features.tables.data.api.dto

import com.google.gson.JsonElement
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.core.data.network.variantes.OpcionDeVarianteDto
import com.jaac.avoqado_tpv.core.data.network.variantes.OpcionesDeVarianteTolerantes
import java.math.BigDecimal

/**
 * Catálogo de productos/categorías para `TableMenuScreen` (Plan C, Task 7) —
 * `GET /tpv/venues/{venueId}/products` y `GET /tpv/venues/{venueId}/categories`
 * (`menu.tpv.controller.ts`, verificado 2026-07-29 contra `tpv.routes.ts`).
 *
 * DTOs PROPIOS de `features/tables/` — a propósito NO se reusa
 * `features/ordering/data/dto/ProductDto.kt` (regla dura del plan: Mesas no
 * importa de `ordering`). Además ese `ProductDto.price` es `Double`; aquí es
 * `BigDecimal` (P1 de hoy: "Money in the Mesas domain is BigDecimal — never
 * Double, ever"). El shape JSON es el MISMO (`product.dashboard.service.ts`),
 * solo cambia el tipo Kotlin que Gson llena.
 */
data class ProductCatalogDto(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("description") val description: String? = null,
    @SerializedName("price") val price: BigDecimal = BigDecimal.ZERO,
    @SerializedName("categoryId") val categoryId: String? = null,
    @SerializedName("category") val category: CategoryCatalogDto? = null,
    @SerializedName("active") val active: Boolean = true,
    @SerializedName("displayOrder") val displayOrder: Int = 0,
    @SerializedName("imageUrl") val imageUrl: String? = null,
    @SerializedName("color") val color: String? = null,
    @SerializedName("modifierGroups") val modifierGroups: List<ProductModifierGroupCatalogDto>? = null,
    // Familia de variantes (opcionales; el server nunca manda `variants`). Lo compartido vive en `core`, no en `ordering`.
    @SerializedName("productGroupId") val productGroupId: String? = null,
    @SerializedName("productGroupName") val productGroupName: String? = null,
    @SerializedName("productGroupImageUrl") val productGroupImageUrl: String? = null,
    @JsonAdapter(OpcionesDeVarianteTolerantes::class)
    @SerializedName("variantOptions") val variantOptions: List<OpcionDeVarianteDto>? = null,
)

data class ProductModifierGroupCatalogDto(
    @SerializedName("group") val group: ModifierGroupCatalogDto,
)

data class ModifierGroupCatalogDto(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("type") val type: String? = null, // SINGLE_CHOICE | MULTIPLE_CHOICE
    @SerializedName("required") val required: Boolean = false,
    @SerializedName("displayOrder") val displayOrder: Int = 0,
    @SerializedName("modifiers") val modifiers: List<ModifierCatalogDto>? = null,
    // hz:5fad4f26:D12: las reglas del grupo, como las lee «Cobrar» (`ModifierGroupDto`). El SERVIDOR no manda `type`: manda
    // `allowMultiple`, nullable para distinguir «no vino» (servidor viejo: se queda `type`) de «false» (radio).
    @SerializedName("minSelections") val minSelections: Int? = null,
    @SerializedName("maxSelections") val maxSelections: Int? = null,
    @SerializedName("allowMultiple") val allowMultiple: Boolean? = null,
    @SerializedName("allowRepeat") val allowRepeat: Boolean = false,
)

data class ModifierCatalogDto(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("price") val price: BigDecimal = BigDecimal.ZERO,
    @SerializedName("displayOrder") val displayOrder: Int = 0,
    /** Tope de veces de esta opción en un grupo que repite (hz:5fad4f26:D12); null = sin tope propio. */
    @SerializedName("maxQuantity") val maxQuantity: Int? = null,
)

/** `{ message, data, correlationId }` — `getProductsHandler` reexportado tal cual bajo `/tpv`. */
data class ProductsCatalogResponse(
    @SerializedName("message") val message: String? = null,
    @SerializedName("data") val data: List<ProductCatalogDto> = emptyList(),
    @SerializedName("correlationId") val correlationId: String? = null,
    /** La hora del SERVIDOR (ISO) de estos precios; viene en la raíz, no en cada producto. */
    @SerializedName("catalogAt") val catalogAt: String? = null,
    /** hz:2eb4740a:D13: los descuentos que se ponen solos, sin convertir: una regla ilegible no debe tumbar el menú. */
    @SerializedName("automaticos") val automaticos: JsonElement? = null,
)

/**
 * `GET /tpv/venues/{venueId}/categories` — arreglo PLANO (sin sobre), a
 * diferencia de `/products` — ver KDoc de `menu.tpv.controller.ts::getCategories`.
 */
data class CategoryCatalogDto(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("venueId") val venueId: String? = null,
    @SerializedName("displayOrder") val displayOrder: Int? = 0,
    @SerializedName("color") val color: String? = null,
    @SerializedName("active") val active: Boolean = true,
)
