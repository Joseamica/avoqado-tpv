package com.jaac.avoqado_tpv.features.ordering.data.mappers

import com.jaac.avoqado_tpv.core.data.network.variantes.datosDeFamiliaDeDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.CategoryDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.IngredientShortageDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.ModifierDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.ModifierGroupDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.ProductDto
import com.jaac.avoqado_tpv.features.ordering.domain.IngredientShortage
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductCategory
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierGroup
import java.math.BigDecimal

/**
 * Product Mappers
 *
 * Maps DTOs from backend API to domain models.
 * Handles:
 * - Price conversion (Double → BigDecimal)
 * - Nested object flattening (category.name, modifierGroups.group.modifiers)
 * - Emoji extraction from category
 * - ModifierType enum mapping
 */

/**
 * Map ProductDto to Product domain model
 *
 * ✅ TOAST PATTERN: Uses unified availableQuantity field for both QUANTITY and RECIPE
 *
 * @param catalogAt hora del SERVIDOR de la raíz de la respuesta (`ProductsResponse.catalogAt`); el producto no la trae.
 */
fun ProductDto.toDomain(catalogAt: String? = null): Product {
    return Product(
        id = id,
        name = name,
        sku = sku,
        price = BigDecimal(price.toString()),
        categoryId = categoryId,
        categoryName = category.name,
        description = description,
        emoji = category.emoji ?: getCategoryEmojiByName(category.name),
        imageUrl = imageUrl,
        available = active && hasStock(),
        displayOrder = displayOrder,
        // Inventory tracking (Toast POS pattern - unified field)
        trackInventory = trackInventory,
        inventoryMethod = inventoryMethod,
        // hz:9a3fa1e1:D4: la terminal sólo guarda `available` (activo Y con existencia). Un 0 queda escrito sólo en lo activo: así Mesas, sin
        // internet, ofrece también lo que está en 0 (se vende igual, hz:bddf63f4:D2) y no lo que el dueño apagó (`getAvailableProducts`).
        availableQuantity = if (active && trackInventory) availableQuantity ?: 0 else availableQuantity?.takeIf { it > 0 },
        // Modifier groups (for product customization)
        modifierGroups = modifierGroups?.map { it.group.toDomain() } ?: emptyList(),
        // Category color for visual distinction (Square/Toast pattern)
        // If backend doesn't provide, Product.effectiveCategoryColor auto-generates
        categoryColor = category.color,
        // Category active status (from dashboard toggle)
        // Used to filter inactive categories in getCategories()
        categoryIsActive = category.isActive,
        categoryDisplayOrder = category.displayOrder ?: 0,
        // ✅ FASE 2: ingredient shortage detail (RECIPE only; null on older backends)
        limitingIngredient = limitingIngredient?.toDomain(),
        insufficientIngredients = insufficientIngredients?.map { it.toDomain() } ?: emptyList(),
        // Familia de variantes: se arma UNA vez aquí (la agrupación la lee muchas veces por producto); null = producto suelto
        familia = datosDeFamiliaDeDto(productGroupId, productGroupName, productGroupImageUrl, variantOptions),
        gtin = gtin,
        catalogAt = catalogAt
    )
}

/**
 * Map IngredientShortageDto to domain (Fase 2)
 */
fun IngredientShortageDto.toDomain(): IngredientShortage {
    return IngredientShortage(
        rawMaterialId = rawMaterialId ?: "",
        name = name,
        required = required ?: 0.0,
        available = available ?: 0.0,
        unit = unit ?: "",
        maxPortions = maxPortions ?: 0
    )
}

/**
 * Map CategoryDto to ProductCategory domain model
 *
 * Includes color for UI theming (Square/Toast pattern).
 * If backend doesn't provide color, auto-generated in domain model.
 */
fun CategoryDto.toDomain(): ProductCategory {
    return ProductCategory(
        id = id,
        name = name,
        displayOrder = displayOrder ?: 0,
        productCount = 0,  // Will be calculated when loading products
        emoji = emoji ?: getCategoryEmojiByName(name),
        color = color,  // Pass through from backend (null = auto-generate in domain)
        isActive = isActive  // Active status from dashboard toggle
    )
}

/**
 * Map ModifierDto to ProductModifier domain model
 */
fun ModifierDto.toDomain(type: ModifierType): ProductModifier {
    return ProductModifier(
        id = id,
        name = name,
        priceAdjustment = BigDecimal(priceAdjustment.toString()),
        type = type,
        required = false,  // Individual modifiers are not required, groups can be
        displayOrder = displayOrder,
        maxQuantity = maxQuantity
    )
}

/**
 * Map ModifierGroupDto to ModifierGroup domain model
 *
 * Selection rules:
 * - required: Basic flag (at least 1 selection)
 * - minSelections: Override minimum (e.g., 2 means must pick at least 2)
 * - maxSelections: Maximum allowed (e.g., 3 means can pick up to 3)
 */
fun ModifierGroupDto.toDomain(): ModifierGroup {
    // El SERVIDOR no manda `type`: manda `allowMultiple` (hz:5fad4f26:D9). Con él, false = radio (elegir otra reemplaza) y true =
    // casillas. Sin él (servidor o datos viejos), la regla de antes: `type`, y si tampoco viene, casillas.
    val varias = allowMultiple
    val modifierType = when {
        varias != null -> if (varias) ModifierType.MULTIPLE_CHOICE else ModifierType.SINGLE_CHOICE
        type?.uppercase() == "SINGLE_CHOICE" -> ModifierType.SINGLE_CHOICE
        else -> ModifierType.MULTIPLE_CHOICE
    }

    return ModifierGroup(
        id = id,
        name = name,
        modifiers = modifiers?.map { it.toDomain(modifierType) } ?: emptyList(),
        type = modifierType,
        required = required,
        displayOrder = displayOrder,
        minSelections = minSelections,
        maxSelections = maxSelections,
        allowMultiple = allowMultiple ?: false,
        allowRepeat = allowRepeat
    )
}

/**
 * Check if product has stock (for inventory-tracked products)
 *
 * ✅ TOAST PATTERN: Uses unified availableQuantity field
 *
 * Logic:
 * - trackInventory = false → Always available (unlimited stock)
 * - trackInventory = true → Check availableQuantity > 0
 *   - QUANTITY: Backend returns inventory.currentStock
 *   - RECIPE: Backend calculates portions from ingredients
 * - No availableQuantity → Treat as available (backward compatibility)
 */
private fun ProductDto.hasStock(): Boolean {
    return if (trackInventory) {
        (availableQuantity ?: 0) > 0  // ✅ Works for both QUANTITY and RECIPE
    } else {
        true  // No tracking → unlimited stock
    }
}

/**
 * Get default emoji for category based on name
 *
 * Fallback when category doesn't have emoji in database.
 * Uses Spanish category names (Bebidas, Comidas, Postres).
 */
private fun getCategoryEmojiByName(categoryName: String): String {
    return when {
        categoryName.contains("bebida", ignoreCase = true) -> "🥤"
        categoryName.contains("comida", ignoreCase = true) -> "🍽️"
        categoryName.contains("postre", ignoreCase = true) -> "🍰"
        categoryName.contains("entrada", ignoreCase = true) -> "🥗"
        categoryName.contains("plato", ignoreCase = true) -> "🍽️"
        categoryName.contains("pizza", ignoreCase = true) -> "🍕"
        categoryName.contains("hamburguesa", ignoreCase = true) -> "🍔"
        categoryName.contains("taco", ignoreCase = true) -> "🌮"
        categoryName.contains("sushi", ignoreCase = true) -> "🍣"
        categoryName.contains("café", ignoreCase = true) -> "☕"
        categoryName.contains("cerveza", ignoreCase = true) -> "🍺"
        categoryName.contains("vino", ignoreCase = true) -> "🍷"
        else -> "🍽️"  // Default food emoji
    }
}
