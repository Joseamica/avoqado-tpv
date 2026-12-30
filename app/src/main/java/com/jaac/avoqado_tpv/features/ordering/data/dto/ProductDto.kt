package com.jaac.avoqado_tpv.features.ordering.data.dto

import com.google.gson.JsonElement
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.core.data.network.variantes.OpcionDeVarianteDto
import com.jaac.avoqado_tpv.core.data.network.variantes.OpcionesDeVarianteTolerantes

/**
 * Product Data Transfer Object
 *
 * Maps backend Product model (Prisma) to Android DTO.
 * Backend returns products with nested category, modifierGroups, inventory.
 *
 * Backend structure (from product.dashboard.service.ts):
 * ```typescript
 * {
 *   id: string
 *   name: string
 *   description?: string
 *   price: number
 *   type: ProductType (SIMPLE | VARIANT)
 *   sku: string
 *   categoryId: string
 *   active: boolean
 *   displayOrder: number
 *   trackInventory: boolean
 *   inventoryMethod: 'QUANTITY' | 'RECIPE' | null
 *   imageUrl?: string
 *   category: { id, name, venueId }
 *   inventory?: { stockQuantity, lowStockThreshold }
 *   modifierGroups: [{ group: { id, name, modifiers: [...] } }]
 * }
 * ```
 */
data class ProductDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("name")
    val name: String,

    @SerializedName("description")
    val description: String?,

    @SerializedName("price")
    val price: Double,

    @SerializedName("type")
    val type: String,  // SIMPLE, VARIANT

    @SerializedName("sku")
    val sku: String,

    // Código de barras del fabricante; opcional (un server viejo no lo manda).
    @SerializedName("gtin")
    val gtin: String? = null,

    @SerializedName("categoryId")
    val categoryId: String,

    @SerializedName("active")
    val active: Boolean,

    @SerializedName("displayOrder")
    val displayOrder: Int,

    @SerializedName("trackInventory")
    val trackInventory: Boolean,

    @SerializedName("inventoryMethod")
    val inventoryMethod: String?,  // QUANTITY, RECIPE, null

    @SerializedName("imageUrl")
    val imageUrl: String?,

    @SerializedName("category")
    val category: CategoryDto,

    @SerializedName("inventory")
    val inventory: InventoryDto?,

    @SerializedName("modifierGroups")
    val modifierGroups: List<ProductModifierGroupDto>?,

    // ✅ TOAST PATTERN: Unified field for both QUANTITY and RECIPE tracking
    // Backend calculates this for both types:
    // - QUANTITY: Returns inventory.currentStock
    // - RECIPE: Calculates available portions from ingredients
    @SerializedName("availableQuantity")
    val availableQuantity: Int?,

    // ✅ FASE 2 (optional, RECIPE only): which raw material is the bottleneck,
    // and which ones can't make even one portion. Lets the TPV tell the cashier
    // exactly WHAT ran out instead of a generic "SIN INSUMOS".
    // Null on QUANTITY products and on older backends → TPV falls back to generic.
    @SerializedName("limitingIngredient")
    val limitingIngredient: IngredientShortageDto? = null,

    @SerializedName("insufficientIngredients")
    val insufficientIngredients: List<IngredientShortageDto>? = null,

    // Familia de variantes (talla/color). Los 4 campos son opcionales: un producto suelto o un server viejo no los manda (null).
    // El server NUNCA manda `variants`; la terminal no lo declara. `variantOptions` con forma rara se lee como null y el producto
    // sale suelto, en vez de tumbar el catálogo entero (ver [OpcionesDeVarianteTolerantes]).
    @SerializedName("productGroupId")
    val productGroupId: String? = null,

    @SerializedName("productGroupName")
    val productGroupName: String? = null,

    @SerializedName("productGroupImageUrl")
    val productGroupImageUrl: String? = null,

    @JsonAdapter(OpcionesDeVarianteTolerantes::class)
    @SerializedName("variantOptions")
    val variantOptions: List<OpcionDeVarianteDto>? = null
)

/**
 * Ingredient shortage DTO (Fase 2)
 *
 * Backend: product.dashboard.service.ts → computeRecipeShortage()
 * Describes a recipe raw material and how far its stock is from one portion.
 */
data class IngredientShortageDto(
    @SerializedName("rawMaterialId")
    val rawMaterialId: String?,

    @SerializedName("name")
    val name: String,

    @SerializedName("required")
    val required: Double?,

    @SerializedName("available")
    val available: Double?,

    @SerializedName("unit")
    val unit: String?,

    @SerializedName("maxPortions")
    val maxPortions: Int?
)

/**
 * Category DTO
 *
 * Maps to backend MenuCategory model.
 * Includes optional color for UI theming (Square/Toast pattern).
 */
data class CategoryDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("name")
    val name: String,

    @SerializedName("venueId")
    val venueId: String,

    @SerializedName("displayOrder")
    val displayOrder: Int? = 0,

    @SerializedName("emoji")
    val emoji: String? = null,

    // UI theming - hex color string (e.g., "#4CAF50")
    // Backend: MenuCategory.color (already exists in Prisma schema)
    @SerializedName("color")
    val color: String? = null,

    // Active status - determines if category is visible in menus
    // Backend: MenuCategory.active (toggle in dashboard)
    @SerializedName("active")
    val isActive: Boolean = true
)

/**
 * Inventory DTO - Maps to Inventory table (for QUANTITY tracking)
 *
 * Backend Schema (Prisma):
 * - currentStock: Decimal (Postgres) → Double (JSON)
 * - reservedStock: Decimal → Double
 * - minimumStock: Decimal → Double
 * - maximumStock: Decimal? → Double?
 */
data class InventoryDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("currentStock")
    val currentStock: Double,

    @SerializedName("reservedStock")
    val reservedStock: Double,

    @SerializedName("minimumStock")
    val minimumStock: Double,

    @SerializedName("maximumStock")
    val maximumStock: Double?
)

/**
 * Product Modifier Group DTO (join table)
 */
data class ProductModifierGroupDto(
    @SerializedName("group")
    val group: ModifierGroupDto
)

/**
 * Modifier Group DTO
 */
data class ModifierGroupDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("name")
    val name: String,

    @SerializedName("type")
    val type: String?,  // SINGLE_CHOICE, MULTIPLE_CHOICE (nullable - backend may not set this)

    @SerializedName("required")
    val required: Boolean,

    @SerializedName("displayOrder")
    val displayOrder: Int,

    @SerializedName("modifiers")
    val modifiers: List<ModifierDto>?,

    // Selection rules from dashboard
    @SerializedName("minSelections")
    val minSelections: Int? = null,  // Minimum selections required (null = no min, use 'required' for at least 1)

    @SerializedName("maxSelections")
    val maxSelections: Int? = null,  // Maximum selections allowed (null = no limit)

    // Repetir la misma opción («Verde ×2»): el SERVIDOR los manda en cada grupo. Un servidor viejo no: false, cada opción una vez.
    // `allowMultiple` es nullable para distinguir «no vino» de «false» (Gson deja null un Boolean? que falta).
    @SerializedName("allowMultiple")
    val allowMultiple: Boolean? = null,

    @SerializedName("allowRepeat")
    val allowRepeat: Boolean = false
)

/**
 * Modifier DTO
 *
 * Backend Modifier model has "price" field, not "priceAdjustment".
 * This represents the ABSOLUTE price of the modifier (e.g., $12.50),
 * not a relative adjustment to product price.
 */
data class ModifierDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("name")
    val name: String,

    @SerializedName("price")  // ✅ FIXED: Backend sends "price", not "priceAdjustment"
    val priceAdjustment: Double,  // Keep property name for compatibility with existing code

    @SerializedName("displayOrder")
    val displayOrder: Int,

    // Tope de veces de ESTA opción en un grupo que repite; null = hasta el máximo del grupo (o servidor viejo).
    @SerializedName("maxQuantity")
    val maxQuantity: Int? = null
)

/**
 * Products Response wrapper
 *
 * Backend returns: { message: string, data: Product[], correlationId: string }
 */
data class ProductsResponse(
    @SerializedName("message")
    val message: String?,

    @SerializedName("data")
    val data: List<ProductDto>,

    @SerializedName("correlationId")
    val correlationId: String?,

    // Hora del SERVIDOR (ISO) tomada ANTES de leer los productos; opcional (un server viejo no la manda). Se copia a cada producto.
    @SerializedName("catalogAt")
    val catalogAt: String? = null,

    // Los descuentos que se ponen solos (hz:2eb4740a:D13), sin convertir: una regla ilegible no debe tumbar el menú. Un server viejo no los manda.
    @SerializedName("automaticos")
    val automaticos: JsonElement? = null,
)

/**
 * Product Response wrapper (single product)
 *
 * ✅ BARCODE QUICK ADD: Used for barcode search endpoint
 * Backend returns: { message: string, data: Product, correlationId: string }
 */
data class ProductResponse(
    @SerializedName("message")
    val message: String?,

    @SerializedName("data")
    val data: ProductDto,

    @SerializedName("correlationId")
    val correlationId: String?,

    // Igual que [ProductsResponse.catalogAt]: la manda la búsqueda por código (S1); el alta rápida no.
    @SerializedName("catalogAt")
    val catalogAt: String? = null
)

/**
 * Quick Add Product Request
 *
 * ✅ BARCODE QUICK ADD: Create product on-the-fly from barcode scan
 * (Square POS pattern)
 *
 * Request body for POST /venues/{venueId}/products/quick-add
 */
data class QuickAddProductRequest(
    @SerializedName("barcode")
    val barcode: String,

    @SerializedName("name")
    val name: String,

    @SerializedName("price")
    val price: Double,

    @SerializedName("categoryId")
    val categoryId: String? = null,

    @SerializedName("trackInventory")
    val trackInventory: Boolean = false
)
