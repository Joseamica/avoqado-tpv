package com.jaac.avoqado_tpv.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.jaac.avoqado_tpv.core.data.local.entities.ProductEntity

/**
 * DAO for Product cache operations.
 *
 * **Cache Strategy (Toast POS Pattern):**
 * - Upsert products (replace on conflict)
 * - TTL: 24 hours
 * - Tenant isolation: Always filter by venue_id
 *
 * **Performance:**
 * - Indexed queries for fast category/availability filtering
 * - Batch upsert for network refresh (single transaction)
 */
@Dao
interface ProductDao {

    /**
     * Get all cached products for a venue.
     *
     * @param venueId Venue ID (tenant isolation)
     * @return List of products sorted by (category, display_order)
     */
    @Query(
        """
        SELECT * FROM products
        WHERE venue_id = :venueId
        ORDER BY category_id ASC, display_order ASC
        """
    )
    suspend fun getAllProducts(venueId: String): List<ProductEntity>

    /**
     * Get cached products by category.
     *
     * @param venueId Venue ID (tenant isolation)
     * @param categoryId Category ID to filter
     * @return List of products in category
     */
    @Query(
        """
        SELECT * FROM products
        WHERE venue_id = :venueId AND category_id = :categoryId
        ORDER BY display_order ASC
        """
    )
    suspend fun getProductsByCategory(venueId: String, categoryId: String): List<ProductEntity>

    /**
     * Lo que se puede vender, en el orden del menú: primero el de sus categorías (hz:9a3fa1e1:D4: por `category_id` salían en el orden en
     * que se crearon y, sin internet, el menú de Mesas cambiaba de orden). Incluye lo activo sin existencia: con internet también se vende, y
     * esconderlo dejaba a un restaurante con el inventario sin capturar con medio menú. Un 0 guardado es de algo activo (`ProductDto.toDomain`).
     *
     * @param venueId Venue ID (tenant isolation)
     */
    @Query(
        """
        SELECT p.* FROM products p
        LEFT JOIN product_categories c ON c.venue_id = p.venue_id AND c.category_id = p.category_id
        WHERE p.venue_id = :venueId AND (p.available = 1 OR (p.track_inventory = 1 AND p.available_quantity <= 0))
        ORDER BY c.display_order IS NULL, c.display_order ASC, p.category_id ASC, p.display_order ASC
        """
    )
    suspend fun getAvailableProducts(venueId: String): List<ProductEntity>

    /**
     * Get a single product by ID.
     *
     * @param venueId Venue ID (tenant isolation)
     * @param productId Backend product ID
     * @return Product or null if not cached
     */
    @Query(
        """
        SELECT * FROM products
        WHERE venue_id = :venueId AND product_id = :productId
        LIMIT 1
        """
    )
    suspend fun getProductById(venueId: String, productId: String): ProductEntity?

    /**
     * Get a single product by SKU (barcode).
     *
     * ✅ BARCODE QUICK ADD: Fast lookup for scanned barcodes
     * Uses indexed query for O(1) search
     *
     * @param venueId Venue ID (tenant isolation)
     * @param sku SKU (barcode) to search
     * @return Product or null if not found in cache
     */
    @Query(
        """
        SELECT * FROM products
        WHERE venue_id = :venueId AND sku = :sku
        LIMIT 1
        """
    )
    suspend fun getProductBySku(venueId: String, sku: String): ProductEntity?

    /**
     * Busca un código escaneado o tecleado en el catálogo guardado (sin red): por SKU o por GTIN, y si los dos casan con productos
     * distintos gana el del SKU. Un código vacío nunca encuentra nada (un producto sin SKU no se agrega «al azar»).
     */
    @Query(
        """
        SELECT * FROM products
        WHERE venue_id = :venueId AND :codigo <> '' AND (sku = :codigo OR gtin = :codigo)
        ORDER BY CASE WHEN sku = :codigo THEN 0 ELSE 1 END
        LIMIT 1
        """
    )
    suspend fun getProductByCodigo(venueId: String, codigo: String): ProductEntity?

    /**
     * Upsert products (batch insert/update).
     *
     * **Strategy:** REPLACE on conflict (venue_id, product_id unique index)
     *
     * @param products List of products to cache
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProducts(products: List<ProductEntity>)

    /**
     * Reemplazo EXACTO del catálogo guardado de un negocio, en una sola transacción: lo que ya no manda el server desaparece.
     * No depende de la hora y no toca a otros negocios. Lo llama sólo `CatalogoGuardado`,
     * y sólo cuando el server contestó bien.
     */
    @Transaction
    suspend fun reemplazarCatalogo(venueId: String, entidades: List<ProductEntity>) {
        deleteAllProducts(venueId)
        upsertProducts(entidades)
    }

    /**
     * Delete all products for a venue (cache invalidation).
     *
     * **Use Cases:**
     * - Venue switch
     * - Logout
     * - Explicit refresh
     *
     * @param venueId Venue ID to clear cache
     */
    @Query("DELETE FROM products WHERE venue_id = :venueId")
    suspend fun deleteAllProducts(venueId: String)

    /**
     * Get cache timestamp (to check if refresh is needed).
     *
     * @param venueId Venue ID
     * @return Latest cache timestamp or null if no products cached
     */
    @Query(
        """
        SELECT MAX(cached_at) FROM products
        WHERE venue_id = :venueId
        """
    )
    suspend fun getLatestCacheTimestamp(venueId: String): Long?
}
