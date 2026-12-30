package com.jaac.avoqado_tpv.core.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.jaac.avoqado_tpv.core.data.local.converters.ProductTypeConverters
import com.jaac.avoqado_tpv.core.data.local.dao.CachedShiftDao
import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.core.data.local.dao.DraftOrderDao
import com.jaac.avoqado_tpv.core.data.local.dao.DraftOrderItemDao
import com.jaac.avoqado_tpv.core.data.local.dao.FloorElementDao
import com.jaac.avoqado_tpv.core.data.local.dao.HistoricalPeriodDao
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.local.dao.PendingRefundDao
import com.jaac.avoqado_tpv.core.data.local.dao.ProductCategoryDao
import com.jaac.avoqado_tpv.core.data.local.dao.ProductDao
import com.jaac.avoqado_tpv.core.data.local.dao.TableDao
import com.jaac.avoqado_tpv.core.data.local.entities.CachedShiftEntity
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.data.local.entities.FloorElementEntity
import com.jaac.avoqado_tpv.features.verification.data.local.ActionableSaleCacheDao
import com.jaac.avoqado_tpv.features.verification.data.local.ActionableSaleCacheEntity
import com.jaac.avoqado_tpv.features.verification.data.local.ProofOfSaleQueueDao
import com.jaac.avoqado_tpv.features.verification.data.local.ProofOfSaleQueueEntity
import com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderEntity
import com.jaac.avoqado_tpv.core.data.local.entities.DraftOrderItemEntity
import com.jaac.avoqado_tpv.core.data.local.entities.HistoricalPeriodEntity
import com.jaac.avoqado_tpv.core.data.local.entities.ProductCategoryEntity
import com.jaac.avoqado_tpv.core.data.local.entities.ProductEntity
import com.jaac.avoqado_tpv.core.data.local.entities.TableEntity
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.local.entity.PendingRefundEntity
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayMerchantCacheDao
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayMerchantCacheEntity
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentRequestDao
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentRequestEntity

/**
 * Room database for Avoqado TPV local data persistence.
 *
 * **Current Version:** 30
 * - v29 → v30: `pending_refunds` — cola durable de REEMBOLSOS (el reembolso que el SDK ya hizo no se pierde; 2026-09-03/04)
 * - v1 → v2: Added blumonSerialNumber to PendingPaymentEntity for merchant account tracking
 * - v2 → v3: Added merchantAccountId to PendingPaymentEntity (provider-agnostic migration)
 * - v3 → v4: Added rating to PendingPaymentEntity (user rating feature - 2025-01-11)
 * - v4 → v5: Added DraftOrderEntity + DraftOrderItemEntity (local-first order management - 2025-01-19)
 * - v5 → v6: Added HistoricalPeriodEntity (offline cache for historical reports - 2025-01-19)
 * - v6 → v7: Fixed FOREIGN KEY with ON UPDATE CASCADE (fixes sync errors - 2025-11-20)
 * - v7 → v8: Added merchant account tracking to DraftOrderEntity (informational, no lock - 2025-11-20)
 * - v8 → v9: Added ProductEntity + ProductCategoryEntity (cache-first product loading - 2025-11-24)
 * - v9 → v10: Added CachedShiftEntity (offline shift status display - Square/Toast prevention pattern - 2025-11-25)
 * - v10 → v11: Added paidAmount/remainingBalance for split payments (2025-11-26)
 * - v11 → v12: Added lastSplitType for split payment type restriction (2025-11-28)
 * - v12 → v13: Added color fields to ProductCategoryEntity and ProductEntity (2025-12-01)
 * - v13 → v14: Added VerificationQueueEntity for Step 4 sale verification queue (2025-12-11) [eliminada en v46, MIGRATION_45_46]
 * - v14 → v15: Added isActive to ProductCategoryEntity (filter inactive categories - 2025-01-13)
 * - v15 → v16: Added categoryIsActive to ProductEntity (category status in product cache - 2025-01-13)
 * - v16 → v17: **🔴 CRITICAL FIX** - Added missing columns to PendingPaymentEntity (venue_id, blumon_serial_number, is_international, authorization_number, device_serial_number) - Fixes production crash on update from v1.1.x (2026-01-19)
 * - v17 → v18: Added tables + floor elements cache for offline floor plan (2026-02-03)
 * - v18 → v19: Schema hash fix (idempotent migration for external_id + table/floor cache) (2026-02-03)
 * - v19 → v20: Added line_position for stable item ordering (2026-02-03)
 * - v20 → v21: Added mosaic_shortcut table for unified Checkout shortcuts (2026-05-08)
 * - v21 → v22: Added angelpay_merchant_cache table (SDK 1.0.5 multi-merchant) (2026-05-18)
 * - v22 → v23: Added idempotency_key to pending_payments (offline queue dedup) (2026-05-29)
 * - v23 → v24: **🔴 CRITICAL FIX** - Rebuilt products table (category_color vs color drift from
 *   MIGRATION_12_13) + normalized historical_periods indices (orphan index from MIGRATION_5_6).
 *   Fixes "Migration didn't properly handle" crash-loop when updating devices installed ≤DB 12 (2026-06-12)
 * - v24 → v25: Processor-aware offline queue — pending_payments carries payment_processor/order/SIM metadata (2026-07-09)
 * - v25 → v26: pending_payments carries terminalPaymentRequestId (POS→TPV arbitration link) (2026-07-14)
 * - v26 → v27: Added payment_attempts — write-ahead ledger de cobros (la libreta) (2026-07-18)
 * - v27 → v28: claim_token/claimed_at en pending_payments — claim atómico por token para que
 *   dos workers concurrentes nunca tomen la misma fila (F-8) (2026-07-24)
 * - v28 → v29: columna `permanent` en pending_payments — resetAllFailed() ya no resucita
 *   los fallos de negocio permanentes (4xx) (F-10) (2026-07-24)
 *
 * **Entities:**
 * - PendingPaymentEntity: Offline queue for failed payment recordings
 * - DraftOrderEntity: Local-first order storage with hybrid sync (Toast POS approach)
 * - DraftOrderItemEntity: Order items with soft delete and debounced sync
 * - HistoricalPeriodEntity: Offline cache for historical sales data (network-first + cache-fallback)
 * - ProductEntity: Cache products for instant offline access (Toast POS pattern)
 * - ProductCategoryEntity: Cache product categories for instant offline access
 * - TableEntity: Cache tables for floor plan + table service (offline-friendly)
 * - FloorElementEntity: Cache floor elements for floor plan (offline-friendly)
 * - CachedShiftEntity: Offline cache for shift status (prevention pattern - shows last known state)
 * - (VerificationQueueEntity: eliminada en v46, MIGRATION_45_46; la reemplaza ProofOfSaleQueueEntity)
 *
 * **Future Entities:**
 * - PaymentHistoryEntity: Local cache of successful payments for offline access
 * - SyncLogEntity: Audit log of all sync attempts
 * - DeviceConfigEntity: Persistent device configuration (terminal ID, merchant accounts, etc.)
 *
 * **Migration Strategy:**
 * - For development: `fallbackToDestructiveMigration()` (data loss acceptable)
 * - For production: Define explicit migrations with `addMigrations(MIGRATION_2_3, ..., MIGRATION_8_9)`
 *
 * **Usage:**
 * ```kotlin
 * // Injected via Hilt
 * @Inject lateinit var database: AvoqadoDatabase
 *
 * // Access DAOs
 * val pendingPaymentDao = database.pendingPaymentDao()
 * val draftOrderDao = database.draftOrderDao()
 * val draftOrderItemDao = database.draftOrderItemDao()
 * val historicalPeriodDao = database.historicalPeriodDao()
 * val productDao = database.productDao()
 * val productCategoryDao = database.productCategoryDao()
 * val cachedShiftDao = database.cachedShiftDao()
 * val proofOfSaleQueueDao = database.proofOfSaleQueueDao() // reemplazó a verificationQueueDao (eliminado en v46)
 * ```
 *
 * **World-Class Examples:**
 * - Square POS: Uses Room for offline order queue + inventory cache + historical reports cache
 * - Toast POS: Room for payment history + shift summaries + debounced order sync + sales analytics cache + product cache
 * - Stripe Terminal: Room for offline transaction queue + reports cache
 */
@Database(
    entities = [
        PendingPaymentEntity::class,
        DraftOrderEntity::class,
        DraftOrderItemEntity::class,
        HistoricalPeriodEntity::class,
        ProductEntity::class,
        ProductCategoryEntity::class,
        TableEntity::class,
        FloorElementEntity::class,
        CachedShiftEntity::class,
        ProofOfSaleQueueEntity::class, // ⭐ v46: cola de fotos/números de vinculación (reemplaza verification_queue, código muerto)
        ActionableSaleCacheEntity::class, // ⭐ v46: lista guardada de ventas con acción pendiente
        com.jaac.avoqado_tpv.core.data.local.entities.MosaicShortcutEntity::class, // ⭐ v21
        AngelPayMerchantCacheEntity::class, // ⭐ v22: AngelPay SDK 1.0.5 multi-merchant cache
        com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity::class, // ⭐ v27: payment_attempts write-ahead ledger (la libreta)
        PendingRefundEntity::class, // ⭐ v31: cola durable de REEMBOLSOS (hermana de pending_payments)
        RemotePaymentRequestEntity::class, // ⭐ v32: inbox durable de cobros POS → TPV (acuse de recibo, nexgo-v2.9.0)
        com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity::class, // v44: mismo dueño Room de Caja
        CachedTimeEntryEntity::class, // ⭐ v43: el checador guardado («Cobrar» sin red)
        com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity::class,
        com.jaac.avoqado_tpv.core.data.local.entity.LocalCryptoOperationEntity::class,
        com.avoqado.cobropropio.libreta.IntentoEntity::class, // ⭐ v48: la libreta del motor propio (sus intentos)
        com.avoqado.cobropropio.libreta.ContadorEntity::class, // ⭐ v48: los contadores del motor propio
        com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadaPendienteEntity::class, // ⭐ v53: checadas por subir
    ],
    // ⭐ Version 31: tabla pending_refunds — el reembolso que el SDK ya hizo no se pierde.
    //
    // 🔴 ES 31 Y NO 30 A PROPÓSITO — COLISIÓN RESUELTA (5-sep-2026). `develop` (worktree
    // `develop-nexgo-integration`, commit 68641a4, tag `nexgo-v2.9.0`) YA declara `version = 30`
    // con OTRA tabla (`remote_payment_requests`) y su propia MIGRATION_29_30. Dos esquemas
    // distintos con el mismo número no pueden coexistir: Room compara un hash de identidad al
    // abrir la base, y toda terminal que tuviera el OTRO v30 entraría en crash-loop al arrancar —
    // sin poder desinstalar para salir. La regla escrita aquí el 3-sep («quien mergee SEGUNDO
    // renumera») se aplica ahora a ESTE árbol: `pending_refunds` pasa a v31.
    //
    // Por eso hay DOS caminos hacia 31, y los dos son obligatorios:
    //   • 29→31  para quien viene de un `main` limpio (nunca vio ningún v30).
    //   • 30→31  para quien ya tiene UN v30, sea el de `develop` (tiene `remote_payment_requests`
    //            y le falta `pending_refunds`) o el de este árbol (el APK Nexgo 2.8.5 ya firmado,
    //            que YA tiene `pending_refunds`). Por eso ese camino es `IF NOT EXISTS` puro:
    //            crea lo que falte y es no-op sobre lo que ya está.
    // `remote_payment_requests` sobrevive como tabla huérfana en las terminales que la tengan:
    // Room sólo valida las tablas de sus @Entity, así que una tabla de más no rompe nada.
    //
    // ⭐ Version 32 (7-sep-2026): `remote_payment_requests`, el inbox durable del acuse de recibo que
    // vivía en `develop` como v30. Al juntar las dos ramas se renumera a 32 (MIGRATION_31_32): la flota
    // en la calle va de 2.7.0 a 2.8.6 (v31 como mucho) y nadie corrió el v30 de `develop`.
    //
    // ⭐ Version 33 (7-sep-2026): cuatro columnas de SPLIT en `pending_payments`. Una fila PERPRODUCT
    // se reproducía como FULLPAYMENT sin productos y otra terminal podía volver a cobrar el mismo
    // artículo (auditoría Codex P1-4). Aditiva y nullable: las filas que ya están en la calle —que
    // pueden contener dinero YA cobrado y sin registrar— se leen como FULLPAYMENT, exactamente el
    // comportamiento que tenían antes.
    //
    // ⭐ Version 34 (11-sep-2026): cancelación segura y desenlace único del cobro remoto (N3 / H.3).
    // `remote_payment_requests` gana `cancel_accepted_at`, `execution_started_at` y `final_emitted_at`
    // (la CERCA: ningún intento nuevo de una solicitud cancelada o ya cerrada), y `payment_attempts`
    // gana `legacy_shadow` (las filas que dejó la libreta SHADOW de 2.9.x no reservan la terminal).
    // 🔴 Cruza versión de esquema: un regreso a 2.9.2 (v33) sería un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`). El retroceso exige un APK de retroceso con v34.
    //
    // ⭐ Version 41 (25-sep-2026): `payment_attempts.process_token`, qué proceso abrió cada cobro («ninguna duda apaga la
    // terminal»: sólo un cobro que ESTE proceso tiene corriendo aparta el aparato). Aditiva y nullable (MIGRATION_40_41).
    // 🔴 Cruza versión de esquema: instalar encima cualquier APK con base v40 (p. ej. la 2.11.2) es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local: libreta, cola de pagos (`pending_payments`),
    // reembolsos pendientes y bandeja de cobros remotos. El retroceso exige un APK de retroceso con v41.
    //
    // ⭐ Version 42 (19-oct-2026): `products` gana `product_group_id`, `product_group_name`, `product_group_image_url` y
    // `variant_options_json` (variantes, bloque 4: Órdenes arma el botón de la familia SIN red). Aditiva y nullable (MIGRATION_41_42).
    // 🔴 Cruza versión de esquema: instalar encima cualquier APK con base v41 (p. ej. la 2.12.6) es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local: libreta, cola de pagos (`pending_payments`),
    // reembolsos pendientes y bandeja de cobros remotos. El retroceso exige un APK de retroceso con v42.
    //
    // ⭐ Version 43 (21-oct-2026, «Cobrar» sin red): `products` gana `gtin` y `catalog_at`; `pending_payments` gana la venta guardada
    // (`order_request_json`, `exito_mostrado`, `acknowledged`, `ticket_json`, `reloj_monotono_al_vender`, `arranque_al_vender`,
    // `requiere_revision`); tabla nueva `cached_time_entry`. Aditiva, nullable o con default (MIGRATION_42_43).
    // 🔴 Cruza versión de esquema: instalar encima cualquier APK con base v42 (p. ej. la 2.13.0) es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local: libreta, cola de pagos (`pending_payments`, con las
    // ventas guardadas sin red), reembolsos pendientes y bandeja de cobros remotos. El retroceso exige un APK de retroceso con v43.
    // ⭐ Version 44: sesiones y operaciones durables de Caja (ver MIGRATION_43_44).
    // ⭐ Version 45 (21-oct-2026, «ninguna duda de cobro sin salida», B1; renumerada el 2-nov al integrar): `remote_payment_requests.execution_closed_at` (la
    // solicitud quedó CERRADA PARA EJECUCIÓN: ningún intento suyo puede seguir vivo ni empezar) y
    // `payment_attempts.sdk_returned_at` (el SDK regresó: terminó toda su interacción con ese intento). Aditiva y nullable
    // (MIGRATION_44_45). D6 (2-nov), en la misma v45 porque aún no se publica: `remote_payment_requests.durable_barrier_version`
    // (la solicitud nació bajo la barrera durable de este APK), con default 0 para todo lo que ya existe.
    // 🔴 Cruza versión de esquema: instalar encima cualquier APK con base v44 (p. ej. la 2.14.0) es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local: libreta, cola de pagos (`pending_payments`),
    // reembolsos pendientes y bandeja de cobros remotos. El retroceso exige un APK de retroceso con v45.
    // ⭐ Version 46 (3-nov-2026, número de vinculación): tablas nuevas `proof_of_sale_queue` y `actionable_sale_cache`; se borra
    // `verification_queue` (código muerto, sin lectores ni escritores). Aditiva salvo ese DROP (MIGRATION_45_46). Nació como v45 en
    // su rama y se renumeró a 46 el 3-nov al integrar la 2.15.0, que ya está en la calle con OTRA v45 (la de arriba).
    // 🔴 Cruza versión de esquema: instalar encima cualquier APK con base v45 (la 2.15.0) o anterior es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local, también la cola de fotos. El retroceso exige un APK con v46.
    // ⭐ Version 47 (17-nov-2026, D5): `pending_payments.card_nature` (crédito/débito del registro original), para que un cobro
    // reproducido desde la cola mande el MISMO método. Aditiva y nullable (MIGRATION_46_47); filas viejas en NULL = como hoy.
    // 🔴 Cruza versión de esquema: instalar encima un APK con base v46 o anterior es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local. El retroceso exige un APK con v47.
    // ⭐ Version 48 (2-dic-2026, motor propio · hito 1): la libreta del motor (`intentos`, `contadores`) vive en esta base, para que
    // cada final de una venta del motor deje su marca en `payment_attempts` en la MISMA transacción. Sólo agrega (MIGRATION_47_48,
    // `CREATE … IF NOT EXISTS` con el DDL de `48.json`); nadie la usa todavía. El PR #124 trae otra v48: la migración que se una
    // segunda se renumera a 49 y copia el cuerpo completo de la otra.
    // 🔴 Cruza versión de esquema: instalar encima un APK con base v47 o anterior es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local. El retroceso exige un APK con v48.
    // ⭐ Version 49 (21-dic-2026, hz:ee73fffa:D1): `pending_payments.proximo_intento_en`, desde qué hora puede volver a subir cada venta.
    // Aditiva, con default 0 = ya (MIGRATION_48_49). La rama del motor (chip y NIP) traía otra v49: se renumera a 50 (acordado).
    // 🔴 Cruza versión de esquema: instalar encima un APK con base v48 o anterior es un downgrade DESTRUCTIVO
    // (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local, también las ventas por subir. El retroceso exige un APK con v49.
    // ⭐ Version 50 (21-dic-2026, motor propio · chip con NIP): `intentos.entrada` y `intentos.cierreDelChip`. Aditiva y nullable
    // (MIGRATION_49_50); las filas de la 49 quedan en NULL.
    // 🔴 Cruza versión de esquema: para retroceder hace falta un APK que YA traiga la v50. Instalar encima uno con base v49 o
    // anterior es un downgrade DESTRUCTIVO (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local, cobros incluidos.
    // ⭐ Version 51 (22-dic-2026, motor propio · meses sin intereses): `intentos.meses`, el plazo de la venta. Aditiva y nullable
    // (MIGRATION_50_51); las filas de la 50 quedan en NULL = de contado.
    // 🔴 Cruza versión de esquema: para retroceder hace falta un APK que YA traiga la v51. Instalar encima uno con base v50 o
    // anterior es un downgrade DESTRUCTIVO (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local, cobros incluidos.
    // ⭐ Version 52 (23-dic-2026, motor propio · débito o crédito): `intentos.tipoDeTarjeta`. Aditiva y nullable (MIGRATION_51_52); las filas
    // de la 51 quedan en NULL = no lo dicen, se registran como hasta hoy.
    // 🔴 Cruza versión de esquema: para retroceder hace falta un APK que YA traiga la v52. Instalar encima uno con base v51 o
    // anterior es un downgrade DESTRUCTIVO (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local, cobros incluidos.
    // ⭐ Version 53 (29-dic-2026, hz:47a60776:D2): `checadas_pendientes`, las entradas y salidas por subir. Tabla nueva; nada más cambia (MIGRATION_52_53).
    // 🔴 Cruza versión de esquema: para retroceder hace falta un APK que YA traiga la v53. Instalar encima uno con base v52 o
    // anterior es un downgrade DESTRUCTIVO (`fallbackToDestructiveMigrationOnDowngrade`) que BORRA la base local, cobros incluidos.
    version = 53,
    exportSchema = true // Schema JSONs in app/schemas/ — canonical DDL for writing migrations
)
@TypeConverters(ProductTypeConverters::class)  // Add ProductTypeConverters for ModifierGroups
abstract class AvoqadoDatabase : RoomDatabase() {

    /**
     * DAO for offline payment queue operations.
     *
     * **Use Cases:**
     * - Insert failed payment recordings
     * - Fetch pending payments for retry
     * - Mark payments as synced after success
     * - Cleanup old synced payments
     */
    abstract fun pendingPaymentDao(): PendingPaymentDao

    /**
     * DAO de la cola durable de REEMBOLSOS.
     *
     * Hermano de [pendingPaymentDao]: mismo claim por token, mismo lease, mismo CAS. Existe porque
     * un reembolso que el SDK ya aprobó y cuyo POST falla hoy se pierde en silencio.
     */
    abstract fun pendingRefundDao(): PendingRefundDao

    /**
     * DAO for local-first draft orders.
     *
     * **Use Cases:**
     * - Create orders locally (instant UI, no network latency)
     * - Sync orders to backend (debounced auto-save)
     * - Track sync status (PENDING, SYNCED, CONFLICT)
     * - Handle multi-terminal conflicts
     */
    abstract fun draftOrderDao(): DraftOrderDao

    /**
     * DAO for draft order items.
     *
     * **Use Cases:**
     * - Add items to orders (local-first)
     * - Soft delete items (mark as DELETED, sync later)
     * - Batch sync pending items to backend
     * - Track item-level sync status
     */
    abstract fun draftOrderItemDao(): DraftOrderItemDao

    /**
     * DAO for historical period cache.
     *
     * **Use Cases:**
     * - Cache historical sales data from network (network-first strategy)
     * - Serve cached data when offline (24h TTL)
     * - Clear stale cache (data older than 24h)
     * - Clear cache on venue switch/logout
     */
    abstract fun historicalPeriodDao(): HistoricalPeriodDao

    /**
     * DAO for product cache.
     *
     * **Use Cases:**
     * - Cache products from backend (cache-first strategy)
     * - Instant offline access (10ms vs 500-1000ms HTTP)
     * - Filter by category, availability
     * - 24h TTL auto-expiration
     */
    abstract fun productDao(): ProductDao

    /**
     * DAO for product category cache.
     *
     * **Use Cases:**
     * - Cache categories from backend
     * - Instant offline access
     * - 24h TTL auto-expiration
     */
    abstract fun productCategoryDao(): ProductCategoryDao

    /**
     * DAO for cached tables (floor plan + table service).
     */
    abstract fun tableDao(): TableDao

    /**
     * DAO for cached floor elements (floor plan decorations).
     */
    abstract fun floorElementDao(): FloorElementDao

    /**
     * DAO for cached shift status.
     *
     * **Use Cases:**
     * - Cache last known shift state when online
     * - Display cached state when offline (prevention pattern)
     * - Show "Último estado conocido (hace X min)" when offline
     * - Block shift open/close operations when offline
     *
     * **Pattern (Square/Toast POS):**
     * - Online: Fetch from network, cache locally
     * - Offline: Show last known state, block operations
     * - Reconnection: Auto-sync via ConnectionEventManager
     */
    abstract fun cachedShiftDao(): CachedShiftDao

    /** Cola durable de fotos y números de vinculación (v46). Su `@Provides` vive en DatabaseModule. */
    abstract fun proofOfSaleQueueDao(): ProofOfSaleQueueDao

    /** Lista guardada de ventas con acción pendiente (v46). */
    abstract fun actionableSaleCacheDao(): ActionableSaleCacheDao

    /**
     * DAO for checkout shortcut tiles (Mosaic/Shortcuts tab).
     *
     * **Use Cases:**
     * - Persist per-venue shortcuts the operator configures in Checkout
     * - Observe shortcut list reactively so the Shortcuts grid stays in sync
     *   with the Configurar tab when the operator edits assignments
     */
    abstract fun mosaicShortcutDao(): com.jaac.avoqado_tpv.core.data.local.dao.MosaicShortcutDao

    /**
     * DAO for cached AngelPay user merchants (SDK 1.0.5 multi-merchant).
     *
     * **Use Cases:**
     * - Instant cold-start render of the merchant switcher (no network wait)
     * - Periodic refresh job (D6 — spec §6.6 / §18.5) replaces the cache atomically
     * - Active-flag sync after `AngelPaySdkGateway.switchMerchant()`
     *
     * **Persistence Policy:**
     * - SAFE: merchantId, name, affiliationNumber, isActive — already exposed by
     *   the authenticated SDK session
     * - NEVER PERSISTED: PIN/credentials (spec §4.5b — in-memory only via
     *   AngelPayCredentialResolver)
     */
    abstract fun angelPayMerchantCacheDao(): AngelPayMerchantCacheDao

    /**
     * DAO for the write-ahead ledger of card-charge attempts (la libreta, v27).
     *
     * **Use Cases:**
     * - Write evidence BEFORE the SDK is invoked (closes the Mindform window)
     * - CAS state transitions at every durable boundary of a charge
     * - Sweep/quarantine of stuck attempts (never feeds reports)
     */
    abstract fun paymentAttemptDao(): com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao

    /** Inbox durable: el request queda en disco antes del ACK y de abrir el SDK. */
    abstract fun remotePaymentRequestDao(): RemotePaymentRequestDao

    /** El checador guardado (v43): la última entrada de reloj conocida por negocio y persona, para saberla sin red. */
    abstract fun cachedTimeEntryDao(): CachedTimeEntryDao

    /** v53: las checadas por subir. Sólo las escribe `ColaDeChecadas`. */
    abstract fun checadasPendientesDao(): com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadasPendientesDao

    abstract fun localShiftSessionDao(): com.jaac.avoqado_tpv.core.data.local.dao.LocalShiftSessionDao
    abstract fun localCryptoOperationDao(): com.jaac.avoqado_tpv.core.data.local.dao.LocalCryptoOperationDao
    abstract fun syncIntentDao(): com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao

    /** v48: la libreta del motor propio en esta base. Sólo la usa `MotorDelProceso` (`Libreta.sobre`): nadie más escribe `intentos`. */
    abstract fun libretaDao(): com.jaac.avoqado_tpv.features.cobropropio.LibretaDaoDeLaApp

    companion object {
        const val DATABASE_NAME = "avoqado_database"

        /**
         * Migration from version 2 to version 3: Add merchantAccountId column.
         *
         * **Provider-Agnostic Migration (2025-01-10)**
         * - Adds merchant_account_id column (structured FK to MerchantAccount)
         * - Preserves existing blumon_serial_number column (legacy fallback)
         * - Default value: "" (empty string) for backward compatibility
         *
         * **Why Migration (Not Destructive):**
         * - Production devices may have queued payments in pending_payments table
         * - Destructive migration would lose offline payment queue
         * - Migration preserves data integrity
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE pending_payments ADD COLUMN merchant_account_id TEXT NOT NULL DEFAULT '';
         * ```
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add merchantAccountId column with default empty string (backward compatibility)
                database.execSQL(
                    "ALTER TABLE pending_payments ADD COLUMN merchant_account_id TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        /**
         * Migration from version 3 to version 4: Add rating column.
         *
         * **User Rating Feature (2025-01-11)**
         * - Adds rating column (nullable Int for 1-5 stars rating)
         * - Default value: NULL (rating is optional)
         * - Preserves existing queued payments
         *
         * **Why Migration (Not Destructive):**
         * - Production devices may have queued payments without rating
         * - Migration preserves offline payment queue integrity
         * - NULL is acceptable for payments without rating
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE pending_payments ADD COLUMN rating INTEGER DEFAULT NULL;
         * ```
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add rating column (nullable)
                database.execSQL(
                    "ALTER TABLE pending_payments ADD COLUMN rating INTEGER DEFAULT NULL"
                )
            }
        }

        /**
         * Migration from version 4 to version 5: Add draft orders tables.
         *
         * **Local-First Order Management (2025-01-19)**
         * - Creates draft_orders table for hybrid sync order storage
         * - Creates draft_order_items table with foreign key to draft_orders
         * - Enables Toast POS approach: local-first + debounced auto-save
         *
         * **Why This Migration:**
         * - Transforms architecture from immediate backend persistence to local-first
         * - Improves UI responsiveness (0ms latency for add/remove items)
         * - Reduces server load (5s debounced sync batches changes)
         * - Enables offline order creation and modification
         *
         * **Tables Created:**
         * 1. **draft_orders**: Order header with sync status tracking
         *    - Indexes: (venue_id, order_number), table_id, sync_status, updated_at
         *    - Supports SYNCED, PENDING, SYNCING, CONFLICT states
         *
         * 2. **draft_order_items**: Order line items with soft delete
         *    - Foreign key: order_id → draft_orders(id) ON DELETE CASCADE
         *    - Indexes: order_id, product_id, sync_status
         *    - Supports SYNCED, PENDING, SYNCING, DELETED states
         *
         * **Sync Strategy:**
         * - Create order locally with UUID (e.g., "local_abc123")
         * - After first sync, replace UUID with server CUID
         * - Debounced auto-save: 5s delay after last change
         * - Immediate sync: Send to Kitchen, Payment, Conflicts
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create draft_orders table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS draft_orders (
                        id TEXT PRIMARY KEY NOT NULL,
                        venue_id TEXT NOT NULL,
                        order_number TEXT NOT NULL,
                        table_id TEXT,
                        table_name TEXT,
                        covers INTEGER NOT NULL,
                        waiter_id TEXT,
                        waiter_name TEXT,
                        customer_name TEXT,
                        customer_phone TEXT,
                        special_requests TEXT,
                        status TEXT NOT NULL,
                        kitchen_status TEXT NOT NULL,
                        payment_status TEXT NOT NULL,
                        order_type TEXT NOT NULL,
                        subtotal TEXT NOT NULL,
                        discount_amount TEXT NOT NULL,
                        tax TEXT NOT NULL,
                        total TEXT NOT NULL,
                        notes TEXT,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL,
                        version INTEGER NOT NULL,
                        sync_status TEXT NOT NULL,
                        is_server_created INTEGER NOT NULL,
                        last_sync_at INTEGER,
                        conflict_data TEXT
                    )
                    """.trimIndent()
                )

                // Create indexes for draft_orders
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_draft_orders_venue_order ON draft_orders(venue_id, order_number)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_orders_table_id ON draft_orders(table_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_orders_sync_status ON draft_orders(sync_status)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_orders_updated_at ON draft_orders(updated_at)"
                )

                // Create draft_order_items table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS draft_order_items (
                        id TEXT PRIMARY KEY NOT NULL,
                        order_id TEXT NOT NULL,
                        product_id TEXT NOT NULL,
                        product_name TEXT NOT NULL,
                        product_sku TEXT,
                        quantity INTEGER NOT NULL,
                        unit_price TEXT NOT NULL,
                        total_price TEXT NOT NULL,
                        modifiers TEXT NOT NULL,
                        notes TEXT,
                        kitchen_status TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        sent_to_kitchen_at INTEGER,
                        sync_status TEXT NOT NULL,
                        is_server_created INTEGER NOT NULL,
                        FOREIGN KEY(order_id) REFERENCES draft_orders(id) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )

                // Create indexes for draft_order_items
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_order_items_order_id ON draft_order_items(order_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_order_items_product_id ON draft_order_items(product_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_order_items_sync_status ON draft_order_items(sync_status)"
                )
            }
        }

        /**
         * Migration from version 5 to version 6: Add historical periods cache table.
         *
         * **Offline Cache for Historical Reports (2025-01-19)**
         * - Creates historical_periods table for network-first + cache-fallback strategy
         * - Enables instant offline access to historical sales data
         * - 24-hour TTL for automatic cache expiration
         *
         * **Why This Migration:**
         * - Improves UX: Show historical data immediately when offline
         * - Reduces API calls: Serve cached data while fetching fresh data
         * - Enables offline analytics: Users can view historical trends without internet
         * - Tenant isolation: Cache scoped to venue_id
         *
         * **Table Created:**
         * **historical_periods**: Cached historical sales data by period
         * - Composite unique index: (venue_id, grouping, period_start) prevents duplicates
         * - Index on cached_at: Fast TTL-based cleanup queries
         * - BigDecimal fields stored as TEXT (Room limitation)
         * - Timestamps stored as INTEGER (Unix milliseconds)
         *
         * **Cache Strategy (Toast POS Pattern):**
         * - Network-first: Try API, cache response, serve cached on offline
         * - Upsert: REPLACE on conflict via unique index
         * - TTL: 24 hours (stale data auto-expires)
         * - Invalidation: Clear on venue switch, logout, or manual refresh
         *
         * **SQL:**
         * ```sql
         * CREATE TABLE historical_periods (
         *   id INTEGER PRIMARY KEY AUTOINCREMENT,
         *   venue_id TEXT NOT NULL,
         *   grouping TEXT NOT NULL,
         *   period_start INTEGER NOT NULL,
         *   period_end INTEGER NOT NULL,
         *   label TEXT NOT NULL,
         *   subtitle TEXT NOT NULL,
         *   total_sales TEXT NOT NULL,
         *   total_orders INTEGER NOT NULL,
         *   total_products INTEGER NOT NULL,
         *   average_order_value TEXT NOT NULL,
         *   sales_change TEXT,
         *   orders_change TEXT,
         *   cached_at INTEGER NOT NULL
         * );
         * CREATE INDEX idx_venue_grouping_period ON historical_periods(venue_id, grouping, period_start);
         * CREATE INDEX idx_cached_at ON historical_periods(cached_at);
         * CREATE UNIQUE INDEX idx_unique_period ON historical_periods(venue_id, grouping, period_start);
         * ```
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create historical_periods table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS historical_periods (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        venue_id TEXT NOT NULL,
                        grouping TEXT NOT NULL,
                        period_start INTEGER NOT NULL,
                        period_end INTEGER NOT NULL,
                        label TEXT NOT NULL,
                        subtitle TEXT NOT NULL,
                        total_sales TEXT NOT NULL,
                        total_orders INTEGER NOT NULL,
                        total_products INTEGER NOT NULL,
                        average_order_value TEXT NOT NULL,
                        sales_change TEXT,
                        orders_change TEXT,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                // Create composite index for efficient queries (venue + grouping + time range)
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_historical_periods_venue_grouping_period ON historical_periods(venue_id, grouping, period_start)"
                )

                // Create index for cache expiration queries
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_historical_periods_cached_at ON historical_periods(cached_at)"
                )

                // Create unique index to prevent duplicate periods (upsert strategy)
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_historical_periods_unique ON historical_periods(venue_id, grouping, period_start)"
                )
            }
        }

        /**
         * Migration from version 6 to version 7: Fix FOREIGN KEY with ON UPDATE CASCADE.
         *
         * **FOREIGN KEY Constraint Fix (2025-11-20)**
         * - Adds ON UPDATE CASCADE to draft_order_items foreign key
         * - Fixes FOREIGN KEY constraint error when syncing orders to server
         * - Enables automatic update of child items when parent order ID changes
         *
         * **Why This Migration:**
         * - Current FK: `FOREIGN KEY(order_id) REFERENCES draft_orders(id) ON DELETE CASCADE`
         * - Problem: When order ID changes from local UUID → server CUID, items can't update
         * - Solution: Add ON UPDATE CASCADE to automatically propagate ID changes
         * - Error fixed: `android.database.sqlite.SQLiteConstraintException: FOREIGN KEY constraint failed`
         *
         * **Migration Strategy (SQLite Limitation):**
         * SQLite doesn't support ALTER FOREIGN KEY, so we must:
         * 1. Create new table with correct FK constraint
         * 2. Copy all data from old table
         * 3. Drop old table
         * 4. Rename new table to original name
         * 5. Recreate indexes
         *
         * **Data Safety:**
         * - All existing data is preserved during table recreation
         * - Transaction ensures atomic operation (all-or-nothing)
         * - Indexes recreated to maintain query performance
         *
         * **SQL:**
         * ```sql
         * -- Create new table with ON UPDATE CASCADE
         * CREATE TABLE draft_order_items_new (
         *   ...,
         *   FOREIGN KEY(order_id) REFERENCES draft_orders(id)
         *     ON DELETE CASCADE
         *     ON UPDATE CASCADE  ← NEW!
         * );
         * -- Copy data
         * INSERT INTO draft_order_items_new SELECT * FROM draft_order_items;
         * -- Replace table
         * DROP TABLE draft_order_items;
         * ALTER TABLE draft_order_items_new RENAME TO draft_order_items;
         * -- Recreate indexes
         * ...
         * ```
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Step 1: Create new table with ON UPDATE CASCADE
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS draft_order_items_new (
                        id TEXT PRIMARY KEY NOT NULL,
                        order_id TEXT NOT NULL,
                        product_id TEXT NOT NULL,
                        product_name TEXT NOT NULL,
                        product_sku TEXT,
                        quantity INTEGER NOT NULL,
                        unit_price TEXT NOT NULL,
                        total_price TEXT NOT NULL,
                        modifiers TEXT NOT NULL,
                        notes TEXT,
                        kitchen_status TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        sent_to_kitchen_at INTEGER,
                        sync_status TEXT NOT NULL,
                        is_server_created INTEGER NOT NULL,
                        FOREIGN KEY(order_id) REFERENCES draft_orders(id)
                            ON DELETE CASCADE
                            ON UPDATE CASCADE
                    )
                    """.trimIndent()
                )

                // Step 2: Copy all data from old table to new table
                database.execSQL(
                    """
                    INSERT INTO draft_order_items_new
                    SELECT * FROM draft_order_items
                    """.trimIndent()
                )

                // Step 3: Drop old table
                database.execSQL("DROP TABLE draft_order_items")

                // Step 4: Rename new table to original name
                database.execSQL("ALTER TABLE draft_order_items_new RENAME TO draft_order_items")

                // Step 5: Recreate indexes
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_order_items_order_id ON draft_order_items(order_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_order_items_product_id ON draft_order_items(product_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_draft_order_items_sync_status ON draft_order_items(sync_status)"
                )
            }
        }

        /**
         * Migration from version 7 to version 8: Add merchant account tracking to orders.
         *
         * **Merchant Account Tracking for Split Payments (2025-11-20)**
         * - Adds merchant_account_id column (tracks last merchant used)
         * - Adds merchant_account_name column (informational/debugging)
         *
         * **Why This Migration:**
         * - Tracks payment history per merchant account (informational)
         * - Supports multi-merchant splits without enforcement
         *
         * **Business Logic:**
         * ```
         * Order created → merchantAccountId = null (no lock yet)
         * First payment processed → merchantAccountId = "merchant_A" (last used)
         * Second payment (split) → can use any merchant; value updates to last used
         * ```
         *
         * **Data Safety:**
         * - Both columns nullable (backwards compatible)
         * - Existing orders: merchantAccountId = null (no restriction)
         * - New orders: merchantAccountId set after first payment
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE draft_orders ADD COLUMN merchant_account_id TEXT DEFAULT NULL;
         * ALTER TABLE draft_orders ADD COLUMN merchant_account_name TEXT DEFAULT NULL;
         * ```
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add merchant_account_id column (nullable - backwards compatible)
                database.execSQL(
                    "ALTER TABLE draft_orders ADD COLUMN merchant_account_id TEXT DEFAULT NULL"
                )

                // Add merchant_account_name column (nullable - for display purposes)
                database.execSQL(
                    "ALTER TABLE draft_orders ADD COLUMN merchant_account_name TEXT DEFAULT NULL"
                )
            }
        }

        /**
         * Migration from version 8 to version 9: Add product cache tables.
         *
         * **Cache-First Product Loading (2025-11-24)**
         * - Creates products table for instant offline access
         * - Creates product_categories table for category filtering
         * - Reduces first paint from 500-1000ms → ~10ms
         *
         * **Why This Migration:**
         * - Eliminates HTTP blocking on first paint (network-first → cache-first)
         * - Improves perceived performance (products appear instantly)
         * - Enables offline product browsing
         * - Reduces server load (cache-first reduces API calls)
         *
         * **Tables Created:**
         * 1. **products**: Product cache with 24h TTL
         *    - Indexed by (venue_id, product_id) for uniqueness
         *    - Indexed by (venue_id, category_id) for fast filtering
         *    - Indexed by (venue_id, available) for available products
         *    - Indexed by cached_at for TTL cleanup
         *
         * 2. **product_categories**: Category cache with 24h TTL
         *    - Indexed by (venue_id, category_id) for uniqueness
         *    - Indexed by cached_at for TTL cleanup
         *
         * **Cache Strategy (Toast POS Pattern):**
         * - Cache-first: Emit cached data immediately (~10ms)
         * - Background refresh: Fetch fresh data from API and update cache
         * - TTL: 24 hours (auto-expire stale data)
         * - Invalidation: Clear on venue switch or explicit refresh
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create products table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS products (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        product_id TEXT NOT NULL,
                        venue_id TEXT NOT NULL,
                        name TEXT NOT NULL,
                        sku TEXT NOT NULL,
                        price TEXT NOT NULL,
                        category_id TEXT NOT NULL,
                        category_name TEXT NOT NULL,
                        description TEXT,
                        emoji TEXT NOT NULL,
                        image_url TEXT,
                        available INTEGER NOT NULL,
                        display_order INTEGER NOT NULL,
                        track_inventory INTEGER NOT NULL,
                        inventory_method TEXT,
                        available_quantity INTEGER,
                        modifier_groups_json TEXT NOT NULL,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                // Create indexes for products
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_products_venue_product ON products(venue_id, product_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_products_venue_category ON products(venue_id, category_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_products_venue_available ON products(venue_id, available)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_products_cached_at ON products(cached_at)"
                )

                // Create product_categories table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS product_categories (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        category_id TEXT NOT NULL,
                        venue_id TEXT NOT NULL,
                        name TEXT NOT NULL,
                        display_order INTEGER NOT NULL,
                        product_count INTEGER NOT NULL,
                        emoji TEXT NOT NULL,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                // Create indexes for product_categories
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_product_categories_venue_category ON product_categories(venue_id, category_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_product_categories_cached_at ON product_categories(cached_at)"
                )
            }
        }

        /**
         * Migration from version 9 to version 10: Add cached shift table.
         *
         * **Offline Shift Status (Square/Toast Prevention Pattern) - 2025-11-25**
         * - Creates cached_shift table for offline shift display
         * - Shows "Último estado conocido" when offline instead of "Sin turno activo"
         * - Blocks shift open/close operations when offline
         *
         * **Why This Migration:**
         * - Improves UX: Don't show misleading "Sin turno activo" when simply offline
         * - Prevents user confusion: Cache shows last known state with timestamp
         * - Prevention pattern: Block operations that could cause conflicts
         * - Square/Toast/Clover use this exact pattern
         *
         * **Table Created:**
         * **cached_shift**: Cached last known shift state
         * - Primary key: shift ID (from server)
         * - Unique index: (venue_id) - only one cached shift per venue
         * - No TTL: Always show last known state
         *
         * **Cache Strategy (Prevention Pattern):**
         * - Online: Fetch from network, cache response
         * - Offline: Show cached state with "hace X min"
         * - Block operations: Shift open/close disabled with tooltip
         * - Auto-sync: ConnectionEventManager triggers refresh on reconnection
         *
         * **SQL:**
         * ```sql
         * CREATE TABLE cached_shift (
         *   id TEXT PRIMARY KEY NOT NULL,
         *   venue_id TEXT NOT NULL,
         *   status TEXT NOT NULL,
         *   staff_id TEXT NOT NULL,
         *   staff_name TEXT NOT NULL,
         *   start_time TEXT NOT NULL,
         *   total_sales TEXT NOT NULL,
         *   total_orders INTEGER NOT NULL,
         *   duration_minutes INTEGER,
         *   cached_at INTEGER NOT NULL
         * );
         * CREATE UNIQUE INDEX idx_venue ON cached_shift(venue_id);
         * ```
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create cached_shift table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS cached_shift (
                        id TEXT PRIMARY KEY NOT NULL,
                        venue_id TEXT NOT NULL,
                        status TEXT NOT NULL,
                        staff_id TEXT NOT NULL,
                        staff_name TEXT NOT NULL,
                        start_time TEXT NOT NULL,
                        total_sales TEXT NOT NULL,
                        total_orders INTEGER NOT NULL,
                        duration_minutes INTEGER,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                // Create unique index for venue_id (only one cached shift per venue)
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_cached_shift_venue_id ON cached_shift(venue_id)"
                )
            }
        }

        /**
         * Migration from version 10 to version 11: Add partial payment tracking to orders.
         *
         * **Split Payments - Partial Payment Tracking (2025-11-26)**
         * - Adds paid_amount column (BigDecimal as String - amount already paid)
         * - Adds remaining_balance column (BigDecimal as String - amount left to pay)
         * - Enables split payment UI to show correct remaining balance
         *
         * **Why This Migration:**
         * - After partial payment, UI should show remaining balance (not total)
         * - Enables "Continuar pagando" flow to display correct amount
         * - Fixes issue: CheckTab/MenuScreen showing total ($168) instead of remaining ($89)
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE draft_orders ADD COLUMN paid_amount TEXT NOT NULL DEFAULT '0';
         * ALTER TABLE draft_orders ADD COLUMN remaining_balance TEXT NOT NULL DEFAULT '0';
         * ```
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add paid_amount column (BigDecimal stored as String)
                database.execSQL(
                    "ALTER TABLE draft_orders ADD COLUMN paid_amount TEXT NOT NULL DEFAULT '0'"
                )

                // Add remaining_balance column (BigDecimal stored as String)
                database.execSQL(
                    "ALTER TABLE draft_orders ADD COLUMN remaining_balance TEXT NOT NULL DEFAULT '0'"
                )
            }
        }

        /**
         * Migration from version 11 to version 12: Add split payment type restriction tracking.
         *
         * **Split Payment Type Restriction (2025-11-28)**
         * - Adds last_split_type column (stores SplitType enum as String: PERPRODUCT, EQUALPARTS, CUSTOMAMOUNT, FULLPAYMENT)
         * - Enables restricting incompatible split options after partial payment
         * - E.g., if first payment was EQUALPARTS, user cannot switch to PERPRODUCT
         *
         * **Why This Migration:**
         * - Bug fix: After EQUALPARTS payment, "Por Productos" option should be hidden
         * - Business logic: Can't mix split methods (causes reconciliation chaos)
         * - UI enforcement: SplitOptionsOverlay filters options based on lastSplitType
         *
         * **Usage:**
         * ```
         * Order with no payments → lastSplitType = null → All options available
         * First payment with EQUALPARTS → lastSplitType = "EQUALPARTS" → Only EQUALPARTS/CUSTOMAMOUNT allowed
         * First payment with PERPRODUCT → lastSplitType = "PERPRODUCT" → Only PERPRODUCT/CUSTOMAMOUNT allowed
         * ```
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE draft_orders ADD COLUMN last_split_type TEXT DEFAULT NULL;
         * ```
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add last_split_type column (nullable - null means no restriction yet)
                database.execSQL(
                    "ALTER TABLE draft_orders ADD COLUMN last_split_type TEXT DEFAULT NULL"
                )
            }
        }

        /**
         * Migration from version 12 to version 13: Add color fields to products and categories.
         *
         * **Color Support for Products/Categories (2025-12-01)**
         * - Adds color column to products table
         * - Adds color column to product_categories table
         * - Enables visual distinction in product catalog
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE products ADD COLUMN color TEXT DEFAULT NULL;
         * ALTER TABLE product_categories ADD COLUMN color TEXT DEFAULT NULL;
         * ```
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add color column to products (nullable)
                database.execSQL(
                    "ALTER TABLE products ADD COLUMN color TEXT DEFAULT NULL"
                )
                // Add color column to product_categories (nullable)
                database.execSQL(
                    "ALTER TABLE product_categories ADD COLUMN color TEXT DEFAULT NULL"
                )
            }
        }

        /**
         * Migration from version 13 to version 14: Add verification queue table.
         *
         * **Step 4 Sale Verification (2025-12-11)**
         * - Creates verification_queue table for offline verification storage
         * - Stores captured photos (local paths + Firebase URLs) and scanned barcodes
         * - Tracks sync status: PENDING → UPLOADING_PHOTOS → SYNCING → SYNCED | FAILED
         *
         * **Why This Migration:**
         * - Enables retail/telecomunicaciones venues to capture sale evidence
         * - Offline-first: Photos stored locally, synced when connection available
         * - Automatic inventory deduction when verification syncs
         *
         * **Table Created:**
         * **verification_queue**: Offline queue for sale verifications
         * - Primary key: UUID (local generation)
         * - Indexes: venueId, paymentId, syncStatus for efficient queries
         * - Supports PENDING, UPLOADING_PHOTOS, SYNCING, SYNCED, FAILED states
         *
         * **Sync Flow:**
         * 1. User captures photo/barcode → saved locally (PENDING)
         * 2. Upload photos to Firebase Storage → (UPLOADING_PHOTOS)
         * 3. Send metadata to backend API → (SYNCING)
         * 4. Backend confirms + deducts inventory → (SYNCED)
         * 5. WorkManager retries failed items periodically
         *
         * **SQL:**
         * ```sql
         * CREATE TABLE verification_queue (
         *   id TEXT PRIMARY KEY NOT NULL,
         *   venueId TEXT NOT NULL,
         *   staffId TEXT NOT NULL,
         *   paymentId TEXT NOT NULL,
         *   orderId TEXT,
         *   photoLocalPaths TEXT NOT NULL,
         *   photoUrls TEXT NOT NULL,
         *   scannedBarcodes TEXT NOT NULL,
         *   syncStatus TEXT NOT NULL,
         *   createdAt INTEGER NOT NULL,
         *   syncAttempts INTEGER NOT NULL DEFAULT 0,
         *   lastSyncError TEXT
         * );
         * CREATE INDEX idx_verification_venue ON verification_queue(venueId);
         * CREATE INDEX idx_verification_payment ON verification_queue(paymentId);
         * CREATE INDEX idx_verification_status ON verification_queue(syncStatus);
         * ```
         */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create verification_queue table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS verification_queue (
                        id TEXT PRIMARY KEY NOT NULL,
                        venueId TEXT NOT NULL,
                        staffId TEXT NOT NULL,
                        paymentId TEXT NOT NULL,
                        orderId TEXT,
                        photoLocalPaths TEXT NOT NULL,
                        photoUrls TEXT NOT NULL,
                        scannedBarcodes TEXT NOT NULL,
                        syncStatus TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        syncAttempts INTEGER NOT NULL DEFAULT 0,
                        lastSyncError TEXT
                    )
                    """.trimIndent()
                )

                // Create index for venue queries
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_verification_queue_venueId ON verification_queue(venueId)"
                )

                // Create index for payment lookups
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_verification_queue_paymentId ON verification_queue(paymentId)"
                )

                // Create index for sync status queries (find pending items)
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_verification_queue_syncStatus ON verification_queue(syncStatus)"
                )
            }
        }

        /**
         * Migration from version 14 to version 15: Add isActive column to product_categories.
         *
         * **Filter Inactive Categories (2025-01-13)**
         * - Adds is_active column to product_categories table
         * - Allows filtering out categories that have been deactivated from the dashboard
         * - Default value: 1 (true) for backward compatibility with existing cached data
         *
         * **Why This Migration:**
         * - Bug fix: Inactive categories (toggle off in dashboard) were still appearing in Kiosk/Menu
         * - Backend sends isActive field in category response
         * - TPV now filters categories by isActive before displaying
         *
         * **Affected Screens:**
         * - KioskScreen: Categories filtered by isActive in KioskViewModel
         * - MenuScreen: Categories filtered by isActive in MenuViewModel
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE product_categories ADD COLUMN is_active INTEGER NOT NULL DEFAULT 1;
         * ```
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add is_active column (default 1 = true for backward compatibility)
                database.execSQL(
                    "ALTER TABLE product_categories ADD COLUMN is_active INTEGER NOT NULL DEFAULT 1"
                )
            }
        }

        /**
         * Migration from version 15 to version 16: Add categoryIsActive column to products.
         *
         * **Category Active Status in Product Cache (2025-01-13)**
         * - Adds category_is_active column to products table
         * - Enables filtering inactive categories when extracting from cached products
         * - Default value: 1 (true) for backward compatibility with existing cached data
         *
         * **Why This Migration:**
         * - Bug fix: Inactive categories were still appearing because getCategories() extracts
         *   categories from products, but the Product domain model didn't have categoryIsActive
         * - Now Product.categoryIsActive carries the category's active status from the API
         * - ProductRepositoryImpl.getCategories() uses this field when building ProductCategory
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE products ADD COLUMN category_is_active INTEGER NOT NULL DEFAULT 1;
         * ```
         */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add category_is_active column (default 1 = true for backward compatibility)
                database.execSQL(
                    "ALTER TABLE products ADD COLUMN category_is_active INTEGER NOT NULL DEFAULT 1"
                )
            }
        }

        /**
         * Migration from version 16 to version 17: Fix pending_payments table schema.
         *
         * **CRITICAL FIX (2026-01-19) - Production Crash**
         * - Adds missing columns to pending_payments table
         * - Fixes "Migration didn't properly handle" crash on app update
         * - Preserves existing payment data
         *
         * **Root Cause:**
         * - Fields were added to PendingPaymentEntity without corresponding migrations
         * - Users updating from v1.1.x to v1.2.0 crashed immediately
         * - fallbackToDestructiveMigration() works only with cache clear (data loss)
         *
         * **Why This Migration:**
         * - Production users CANNOT clear cache (loses pending payments, draft orders)
         * - Must preserve data integrity during update
         * - Enables safe updates from v1.1.x → v1.3.0
         *
         * **Columns Added:**
         * 1. venue_id: Tenant isolation (required for multi-venue support)
         * 2. blumon_serial_number: Legacy merchant tracking
         * 3. is_international: Card origin flag (domestic vs international)
         * 4. authorization_number: Blumon auth code (e.g., "502511")
         * 5. device_serial_number: Terminal attribution (e.g., "AVQD-2841548417")
         *
         * **Default Values (Backward Compatibility):**
         * - venue_id: '' (empty string - will be set by PaymentSyncWorker)
         * - blumon_serial_number: '' (empty string - fallback to merchant_account_id)
         * - is_international: 0 (false - assume domestic)
         * - authorization_number: NULL (optional field)
         * - device_serial_number: NULL (optional field, added 2026-01-08)
         *
         * **Data Safety:**
         * - All existing payments preserved
         * - PaymentSyncWorker will populate empty venue_id on next sync attempt
         * - No data loss during migration
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE pending_payments ADD COLUMN venue_id TEXT NOT NULL DEFAULT '';
         * ALTER TABLE pending_payments ADD COLUMN blumon_serial_number TEXT NOT NULL DEFAULT '';
         * ALTER TABLE pending_payments ADD COLUMN is_international INTEGER NOT NULL DEFAULT 0;
         * ALTER TABLE pending_payments ADD COLUMN authorization_number TEXT DEFAULT NULL;
         * ALTER TABLE pending_payments ADD COLUMN device_serial_number TEXT DEFAULT NULL;
         * ```
         */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Helper function to check if column exists
                fun columnExists(tableName: String, columnName: String): Boolean {
                    val cursor = database.query("PRAGMA table_info($tableName)")
                    cursor.use {
                        val nameIndex = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(nameIndex) == columnName) {
                                return true
                            }
                        }
                    }
                    return false
                }

                // Add venue_id column (tenant isolation) - only if doesn't exist
                if (!columnExists("pending_payments", "venue_id")) {
                    database.execSQL(
                        "ALTER TABLE pending_payments ADD COLUMN venue_id TEXT NOT NULL DEFAULT ''"
                    )
                }

                // Add blumon_serial_number column (legacy merchant tracking) - only if doesn't exist
                if (!columnExists("pending_payments", "blumon_serial_number")) {
                    database.execSQL(
                        "ALTER TABLE pending_payments ADD COLUMN blumon_serial_number TEXT NOT NULL DEFAULT ''"
                    )
                }

                // Add is_international column (card origin flag) - only if doesn't exist
                if (!columnExists("pending_payments", "is_international")) {
                    database.execSQL(
                        "ALTER TABLE pending_payments ADD COLUMN is_international INTEGER NOT NULL DEFAULT 0"
                    )
                }

                // Add authorization_number column (Blumon auth code) - only if doesn't exist
                if (!columnExists("pending_payments", "authorization_number")) {
                    database.execSQL(
                        "ALTER TABLE pending_payments ADD COLUMN authorization_number TEXT DEFAULT NULL"
                    )
                }

                // Add device_serial_number column (terminal attribution) - only if doesn't exist
                if (!columnExists("pending_payments", "device_serial_number")) {
                    database.execSQL(
                        "ALTER TABLE pending_payments ADD COLUMN device_serial_number TEXT DEFAULT NULL"
                    )
                }
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Draft order items: external_id (idempotency line ID)
                database.execSQL(
                    "ALTER TABLE draft_order_items ADD COLUMN external_id TEXT"
                )
                database.execSQL(
                    "UPDATE draft_order_items SET external_id = id WHERE external_id IS NULL"
                )

                // Tables cache
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS tables_cache (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        table_id TEXT NOT NULL,
                        venue_id TEXT NOT NULL,
                        number TEXT NOT NULL,
                        capacity INTEGER NOT NULL,
                        position_x REAL,
                        position_y REAL,
                        shape TEXT NOT NULL,
                        rotation INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        current_order_id TEXT,
                        current_order_number TEXT,
                        current_order_covers INTEGER,
                        current_order_total TEXT,
                        current_order_item_count INTEGER,
                        current_order_waiter_id TEXT,
                        current_order_waiter_name TEXT,
                        current_order_created_at TEXT,
                        area_id TEXT,
                        area_name TEXT,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_tables_cache_venue_id_table_id ON tables_cache(venue_id, table_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_tables_cache_venue_id ON tables_cache(venue_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_tables_cache_cached_at ON tables_cache(cached_at)"
                )

                // Floor elements cache
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS floor_elements_cache (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        element_id TEXT NOT NULL,
                        venue_id TEXT NOT NULL,
                        type TEXT NOT NULL,
                        position_x REAL NOT NULL,
                        position_y REAL NOT NULL,
                        width REAL,
                        height REAL,
                        rotation INTEGER NOT NULL,
                        end_x REAL,
                        end_y REAL,
                        label TEXT,
                        color TEXT,
                        area_id TEXT,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_floor_elements_cache_venue_id_element_id ON floor_elements_cache(venue_id, element_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_floor_elements_cache_venue_id ON floor_elements_cache(venue_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_floor_elements_cache_cached_at ON floor_elements_cache(cached_at)"
                )
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Helper function to check if column exists
                fun columnExists(tableName: String, columnName: String): Boolean {
                    val cursor = database.query("PRAGMA table_info($tableName)")
                    cursor.use {
                        val nameIndex = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(nameIndex) == columnName) {
                                return true
                            }
                        }
                    }
                    return false
                }

                // Draft order items: external_id (idempotency line ID)
                if (!columnExists("draft_order_items", "external_id")) {
                    database.execSQL(
                        "ALTER TABLE draft_order_items ADD COLUMN external_id TEXT"
                    )
                    database.execSQL(
                        "UPDATE draft_order_items SET external_id = id WHERE external_id IS NULL"
                    )
                }

                // Tables cache (idempotent)
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS tables_cache (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        table_id TEXT NOT NULL,
                        venue_id TEXT NOT NULL,
                        number TEXT NOT NULL,
                        capacity INTEGER NOT NULL,
                        position_x REAL,
                        position_y REAL,
                        shape TEXT NOT NULL,
                        rotation INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        current_order_id TEXT,
                        current_order_number TEXT,
                        current_order_covers INTEGER,
                        current_order_total TEXT,
                        current_order_item_count INTEGER,
                        current_order_waiter_id TEXT,
                        current_order_waiter_name TEXT,
                        current_order_created_at TEXT,
                        area_id TEXT,
                        area_name TEXT,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_tables_cache_venue_id_table_id ON tables_cache(venue_id, table_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_tables_cache_venue_id ON tables_cache(venue_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_tables_cache_cached_at ON tables_cache(cached_at)"
                )

                // Floor elements cache (idempotent)
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS floor_elements_cache (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        element_id TEXT NOT NULL,
                        venue_id TEXT NOT NULL,
                        type TEXT NOT NULL,
                        position_x REAL NOT NULL,
                        position_y REAL NOT NULL,
                        width REAL,
                        height REAL,
                        rotation INTEGER NOT NULL,
                        end_x REAL,
                        end_y REAL,
                        label TEXT,
                        color TEXT,
                        area_id TEXT,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_floor_elements_cache_venue_id_element_id ON floor_elements_cache(venue_id, element_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_floor_elements_cache_venue_id ON floor_elements_cache(venue_id)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_floor_elements_cache_cached_at ON floor_elements_cache(cached_at)"
                )
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Helper function to check if column exists
                fun columnExists(tableName: String, columnName: String): Boolean {
                    val cursor = database.query("PRAGMA table_info($tableName)")
                    cursor.use {
                        val nameIndex = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(nameIndex) == columnName) {
                                return true
                            }
                        }
                    }
                    return false
                }

                if (!columnExists("draft_order_items", "line_position")) {
                    database.execSQL(
                        "ALTER TABLE draft_order_items ADD COLUMN line_position INTEGER NOT NULL DEFAULT 0"
                    )
                    database.execSQL(
                        "UPDATE draft_order_items SET line_position = created_at WHERE line_position = 0"
                    )
                }
            }
        }

        /**
         * Migration from version 20 to version 21: Add `mosaic_shortcut` table.
         *
         * **Unified Checkout — Mosaic Shortcuts (2026-05-08)**
         * Adds a new venue-scoped table to back the "Shortcuts" and "Configurar"
         * tabs of the new unified Checkout screen. Operators assign products to
         * positional slots; the table is small (typically <50 rows per venue).
         *
         * **Idempotent:** uses `CREATE TABLE IF NOT EXISTS` and `CREATE INDEX IF NOT EXISTS`.
         * Safe to re-run if a partial migration left the schema half-applied.
         */
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mosaic_shortcut` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `venue_id` TEXT NOT NULL,
                        `product_id` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `label` TEXT NOT NULL,
                        `color_hex` TEXT,
                        `updated_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mosaic_shortcut_venue_id` ON `mosaic_shortcut` (`venue_id`)"
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_mosaic_shortcut_venue_id_position` ON `mosaic_shortcut` (`venue_id`, `position`)"
                )
            }
        }

        /**
         * Migration from version 21 to version 22: Add `angelpay_merchant_cache` table.
         *
         * **AngelPay SDK 1.0.5 Multi-Merchant Offline Cache (2026-05-18)**
         * Mirrors SDK 1.0.5 `MerchantSummary` so the merchant switcher renders
         * instantly on cold start before the periodic refresh job (D6 — spec
         * §6.6 / §18.5) re-fetches the live list.
         *
         * **Idempotent:** `CREATE TABLE IF NOT EXISTS`. Safe to re-run if a
         * partial migration left the schema half-applied. No data preserved
         * (cache table — repopulated by the next refresh).
         *
         * **Privacy:** No PIN/credentials stored (spec §4.5b — in-memory only).
         */
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `angelpay_merchant_cache` (
                        `merchantId` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `affiliationNumber` TEXT NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`merchantId`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Migration from version 22 to version 23: Add idempotency_key to pending_payments.
         *
         * **Offline Queue Idempotency Fix (2026-05-29)**
         * - Adds idempotency_key column (nullable TEXT) to pending_payments table
         * - Carries PaymentContext.idempotencyKey through the offline queue so
         *   PaymentSyncWorker retries send the same UUID the online path would have used
         * - Enables backend @@unique([venueId, idempotencyKey]) dedup for queue retries
         *   (previously only referenceNumber was available as fallback)
         * - Default value: NULL (backwards compatible — old records use referenceNumber dedup)
         *
         * **SQL:**
         * ```sql
         * ALTER TABLE pending_payments ADD COLUMN idempotency_key TEXT DEFAULT NULL;
         * ```
         */
        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE pending_payments ADD COLUMN idempotency_key TEXT DEFAULT NULL")
            }
        }

        /**
         * Migration from version 23 to version 24: Repair schema drift in cache tables.
         *
         * **CRITICAL FIX (2026-06-12) — entity↔migration mismatch from Dec 2025**
         *
         * **Root cause:**
         * - MIGRATION_12_13 added a column named `color` to `products`, but ProductEntity
         *   declares `category_color` (the entity was changed 13 seconds after the migration
         *   in a separate commit and the two never matched). Any device whose `products`
         *   table came through the migration chain (DB ≤12 installs) has a missing
         *   `category_color` + an orphan `color` → Room post-migration validation throws
         *   "Migration didn't properly handle: products" → crash-loop at startup. Fresh
         *   installs (schema generated from the entity) are unaffected, which is why this
         *   stayed latent. Same failure mode MIGRATION_16_17 fixed for `pending_payments`.
         * - MIGRATION_5_6 created an extra composite index on `historical_periods`
         *   (`index_historical_periods_venue_grouping_period`) that the entity never
         *   declared — Room expects exactly 2 indices, migrated devices carry 3 → same
         *   validation crash for devices migrated from DB ≤5.
         *
         * **Strategy (minimal blast radius):**
         * - `products` is rebuilt ONLY on drifted devices — detected by the missing
         *   `category_color` column. Healthy devices (the vast majority: fresh installs
         *   whose `products` already matches the entity) are left UNTOUCHED, so their menu
         *   cache survives the update intact and there is no re-sync blank. Drifted devices
         *   get a clean DROP + CREATE with the exact DDL Room expects (app/schemas/24.json)
         *   — for them the cache (a 24h TTL cache) is repopulated on next menu load, a
         *   negligible cost versus a startup crash-loop.
         * - `historical_periods`: only the index set is normalized (drop orphan/legacy
         *   indices, ensure canonical pair). Data rows are always preserved; on healthy
         *   devices the DROP IF EXISTS / CREATE IF NOT EXISTS are no-ops.
         * - Idempotent and safe to re-run; NO payment tables touched (pending_payments,
         *   draft_orders intact).
         *
         * **DDL copied verbatim from Room's exported schema (app/schemas/.../24.json).**
         */
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Detect the drift: a healthy `products` already has `category_color`; a
                // device migrated from DB ≤12 has the orphan `color` instead.
                fun columnExists(table: String, column: String): Boolean {
                    database.query("PRAGMA table_info($table)").use { cursor ->
                        val nameIndex = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(nameIndex) == column) return true
                        }
                    }
                    return false
                }

                // --- products: rebuild ONLY if drifted (missing `category_color`). Healthy
                // devices keep their cached menu — no DROP, no re-sync blank on update.
                if (!columnExists("products", "category_color")) {
                    database.execSQL("DROP TABLE IF EXISTS `products`")
                    database.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `products` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `product_id` TEXT NOT NULL,
                            `venue_id` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `sku` TEXT NOT NULL,
                            `price` TEXT NOT NULL,
                            `category_id` TEXT NOT NULL,
                            `category_name` TEXT NOT NULL,
                            `description` TEXT,
                            `emoji` TEXT NOT NULL,
                            `image_url` TEXT,
                            `available` INTEGER NOT NULL,
                            `display_order` INTEGER NOT NULL,
                            `track_inventory` INTEGER NOT NULL,
                            `inventory_method` TEXT,
                            `available_quantity` INTEGER,
                            `modifier_groups_json` TEXT NOT NULL,
                            `category_color` TEXT,
                            `category_is_active` INTEGER NOT NULL,
                            `cached_at` INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    // Indices with Room's canonical names (schemas/24.json)
                    database.execSQL(
                        "CREATE UNIQUE INDEX IF NOT EXISTS `index_products_venue_id_product_id` ON `products` (`venue_id`, `product_id`)"
                    )
                    database.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_products_venue_id_category_id` ON `products` (`venue_id`, `category_id`)"
                    )
                    database.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_products_venue_id_available` ON `products` (`venue_id`, `available`)"
                    )
                    database.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_products_cached_at` ON `products` (`cached_at`)"
                    )
                }

                // --- historical_periods: normalize the index set to exactly what the
                // entity declares. Drops the orphan composite index from MIGRATION_5_6
                // and the legacy-named unique index, then recreates the canonical pair.
                // Data rows are preserved (columns already match the entity).
                database.execSQL("DROP INDEX IF EXISTS `index_historical_periods_venue_grouping_period`")
                database.execSQL("DROP INDEX IF EXISTS `index_historical_periods_unique`")
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_historical_periods_venue_id_grouping_period_start` ON `historical_periods` (`venue_id`, `grouping`, `period_start`)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_historical_periods_cached_at` ON `historical_periods` (`cached_at`)"
                )
            }
        }

        /**
         * v24 → v25: processor-aware offline payment queue (2026-07-09).
         *
         * `pending_payments` was built for Blumon FAST payments only; queueing an
         * AngelPay payment (which may belong to an ORDER and carry SIM proof-of-sale
         * metadata) needs extra columns so PaymentSyncWorker can rebuild the exact
         * PaymentContext shape on replay. Purely additive — existing rows default
         * to payment_processor='BLUMON' (their pre-v25 semantics).
         */
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE `pending_payments` ADD COLUMN `payment_processor` TEXT NOT NULL DEFAULT 'BLUMON'"
                )
                database.execSQL("ALTER TABLE `pending_payments` ADD COLUMN `order_id` TEXT")
                database.execSQL("ALTER TABLE `pending_payments` ADD COLUMN `order_number` TEXT")
                database.execSQL("ALTER TABLE `pending_payments` ADD COLUMN `shift_id` TEXT")
                database.execSQL(
                    "ALTER TABLE `pending_payments` ADD COLUMN `is_portabilidad` INTEGER NOT NULL DEFAULT 0"
                )
                database.execSQL("ALTER TABLE `pending_payments` ADD COLUMN `serial_numbers` TEXT")
            }
        }

        /**
         * v26 (2026-07-14) — carry the POS→TPV arbitration link through the offline queue.
         *
         * Additive + nullable: existing queued rows (real money awaiting sync) keep their data
         * and simply get NULL, which replays exactly as before. See
         * [com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity.terminalPaymentRequestId]
         * for why its absence stranded terminals on UNKNOWN.
         */
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `pending_payments` ADD COLUMN `terminal_payment_request_id` TEXT")
            }
        }

        /**
         * v27 (2026-07-18) — la libreta: write-ahead ledger of card-charge attempts.
         *
         * New table only — zero risk to existing rows. Closes the Mindform window
         * ("money moved, no record, no queue"): evidence now exists BEFORE the SDK
         * is invoked. DDL copied verbatim from app/schemas/.../27.json.
         */
        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `payment_attempts` (" +
                        "`attempt_id` TEXT NOT NULL, `venue_id` TEXT NOT NULL, " +
                        "`processor` TEXT NOT NULL, `kind` TEXT NOT NULL DEFAULT 'SALE', " +
                        "`state` TEXT NOT NULL, `state_version` INTEGER NOT NULL DEFAULT 0, " +
                        "`amount_cents` INTEGER NOT NULL, `tip_cents` INTEGER NOT NULL, " +
                        "`currency` TEXT NOT NULL DEFAULT 'MXN', `recording_route` TEXT NOT NULL, " +
                        "`context_schema_version` INTEGER NOT NULL DEFAULT 1, " +
                        "`payment_context_json` TEXT NOT NULL, " +
                        "`operation_id` TEXT, `reference_number` TEXT, `auth_code` TEXT, " +
                        "`host_approved` INTEGER, `masked_pan` TEXT, `card_brand` TEXT, " +
                        "`entry_mode` TEXT, `last_error` TEXT, " +
                        "`verify_attempts` INTEGER NOT NULL DEFAULT 0, `lease_until` INTEGER, " +
                        "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`attempt_id`))"
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_attempts_state` ON `payment_attempts` (`state`)")
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_attempts_venue_id` ON `payment_attempts` (`venue_id`)")
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_attempts_created_at` ON `payment_attempts` (`created_at`)")
            }
        }

        /**
         * v28: claim por token en pending_payments.
         *
         * Sin esto, dos workers concurrentes leen las mismas filas PENDING y registran
         * el mismo pago dos veces (la única defensa era la deduplicación del backend).
         * Aditiva y nullable: las filas existentes quedan sin reclamar, que es correcto.
         */
        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pending_payments ADD COLUMN claim_token TEXT")
                db.execSQL("ALTER TABLE pending_payments ADD COLUMN claimed_at INTEGER")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_pending_payments_claim_token " +
                        "ON pending_payments (claim_token)",
                )
            }
        }

        /**
         * v29: columna `permanent` en pending_payments (F-10).
         *
         * resetAllFailed() volvía a poner en PENDING TODAS las filas FAILED, incluyendo
         * las que fallaron por un 4xx permanente (orden no encontrada, venue inactivo) —
         * se reintentaban en cada reconexión para siempre, quemando MAX_RETRY_ATTEMPTS de
         * nuevo cada vez sin llegar jamás a revisión manual. `permanent` distingue ese
         * caso: lo prende `PendingPaymentDao.markPermanentlyFailed`, lo respeta
         * `resetAllFailed`.
         *
         * Aditiva con default 0: las filas FAILED existentes (de antes de v29, no hay forma
         * de saber si eran permanentes) quedan resucitables — ver
         * `PendingPaymentEntity.permanent` para el razonamiento de ese default.
         */
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pending_payments ADD COLUMN permanent INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v29 → v31 — `pending_refunds`: la cola durable de REEMBOLSOS.
         *
         * Un reembolso que el SDK ya aprobó y cuyo POST falla se perdía en silencio: el
         * `Payment type=REFUND` nunca nacía, el dinero salió del cajón y el corte del turno cuadra
         * de más. Esta tabla es la hermana de `pending_payments` para ese carril.
         *
         * 🔴 **SALTA EL 30 A PROPÓSITO — COLISIÓN RESUELTA (5-sep-2026).** Nació como
         * `MIGRATION_29_30`, pero la rama `codex/nexgo-payment-hotfix-qa` (release `nexgo-v2.9.0`,
         * commit `68641a4`, hoy en `develop`) TAMBIÉN declara la versión 30, con otra tabla:
         * `remote_payment_requests`. Las dos son correctas por separado —cada una sale de un `main`
         * en v29— pero **no pueden coexistir**: son dos esquemas distintos con el mismo número, y
         * Room compara un hash de identidad al abrir la base; toda terminal con el OTRO v30 entraría
         * en crash-loop al arrancar, sin poder desinstalar para salir. La regla que quedó escrita el
         * 3-sep («quien mergee SEGUNDO renumera») se aplica a ESTE árbol: `pending_refunds` es v31.
         *
         * Este camino es para quien viene de un `main` limpio y nunca vio ningún v30. Quien ya tenga
         * uno de los dos v30 entra por [MIGRATION_30_31].
         */
        val MIGRATION_29_31 = object : Migration(29, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                crearPendingRefunds(db)
            }
        }

        /**
         * v30 → v31 — el MISMO `pending_refunds`, para quien ya tiene un v30 de cualquiera de los
         * dos árboles (ver la nota de la colisión en `@Database`).
         *
         * 🔴 Todo es `IF NOT EXISTS` a propósito, y no es pereza: este camino lo recorren DOS
         * poblaciones opuestas. Las terminales con el v30 de `develop` no tienen `pending_refunds`
         * y hay que creárselo; las que ya llevan el APK Nexgo 2.8.5 (v30 de ESTE árbol) SÍ lo
         * tienen, con el mismo DDL, y para ellas la migración tiene que ser un no-op silencioso —
         * un `CREATE TABLE` pelón las tumbaría con «table already exists» en el arranque, que es
         * exactamente el crash-loop que esta renumeración viene a evitar.
         */
        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                crearPendingRefunds(db)
            }
        }

        /**
         * El DDL de `pending_refunds`, en UN solo sitio porque lo comparten los dos caminos.
         *
         * Copiado VERBATIM del esquema que generó Room, no escrito a mano: escribirlo a mano es lo
         * que produjo el drift `color` vs `category_color` de la v23→v24 que dejó aparatos en
         * crash-loop.
         */
        private fun crearPendingRefunds(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `pending_refunds` (`idempotency_key` TEXT NOT NULL, `venue_id` TEXT NOT NULL, `staff_id` TEXT NOT NULL, `processor` TEXT NOT NULL, `original_payment_id` TEXT NOT NULL, `original_order_id` TEXT, `amount` TEXT NOT NULL, `original_total_amount` TEXT NOT NULL, `tip_refund_cents` INTEGER, `is_partial_refund` INTEGER NOT NULL, `refund_reason` TEXT NOT NULL, `merchant_account_id` TEXT NOT NULL, `blumon_serial_number` TEXT NOT NULL, `original_operation_number` INTEGER NOT NULL, `authorization_number` TEXT NOT NULL, `reference_number` TEXT NOT NULL, `masked_pan` TEXT, `card_brand` TEXT, `entry_mode` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `retry_count` INTEGER NOT NULL, `last_error` TEXT, `sync_status` TEXT NOT NULL, `claim_token` TEXT, `claimed_at` INTEGER, `permanent` INTEGER NOT NULL DEFAULT 0, `acknowledged` INTEGER NOT NULL DEFAULT 0, `acknowledged_by` TEXT, `acknowledged_at` INTEGER, PRIMARY KEY(`idempotency_key`))"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_refunds_sync_status` ON `pending_refunds` (`sync_status`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_refunds_created_at` ON `pending_refunds` (`created_at`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_refunds_venue_id` ON `pending_refunds` (`venue_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_refunds_claim_token` ON `pending_refunds` (`claim_token`)")
        }

        /**
         * v31 → v32 — `remote_payment_requests`: inbox durable para cobros delegados por el POS
         * (acuse de recibo, nexgo-v2.9.0). Venía como MIGRATION_29_30 en `develop`; se renumera a
         * 31→32 porque `main` ya ocupó 29→31 y 30→31 con `pending_refunds`, y ninguna terminal en la
         * calle corrió jamás el v30 de `develop` (medido 7-sep-2026: la flota va de 2.7.0 a 2.8.6).
         *
         * Aditiva: no toca pending_payments, payment_attempts ni pending_refunds, que pueden contener
         * dinero aprobado pendiente de registrar. El PK request_id hace idempotente toda reentrega
         * del servidor. `IF NOT EXISTS` por si una terminal de laboratorio ya tenía la tabla huérfana.
         */
        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS remote_payment_requests (
                        request_id TEXT PRIMARY KEY NOT NULL,
                        venue_id TEXT NOT NULL,
                        amount_cents INTEGER NOT NULL,
                        tip_cents INTEGER NOT NULL,
                        rating INTEGER,
                        skip_review INTEGER NOT NULL,
                        order_id TEXT,
                        processed_by_staff_id TEXT,
                        sender_device_name TEXT,
                        source_timestamp TEXT NOT NULL,
                        status TEXT NOT NULL,
                        final_result_json TEXT,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_remote_payment_requests_venue_id_status " +
                        "ON remote_payment_requests (venue_id, status)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_remote_payment_requests_created_at " +
                        "ON remote_payment_requests (created_at)",
                )
            }
        }

        /**
         * v32 → v33 — el SPLIT de la orden sobrevive a la cola offline.
         *
         * `pending_payments` no guardaba `splitType`/`paidProductIds`, así que un cobro PERPRODUCT
         * encolado sin red se reproducía como FULLPAYMENT **sin productos**. El servidor sólo crea
         * la `PaymentAllocation` por artículo cuando le llegan `PERPRODUCT` + `paidProductIds`
         * (`payment.tpv.service.ts`), de modo que la orden se quedaba con el artículo marcado como
         * NO pagado y otra terminal podía cobrarlo por segunda vez (auditoría Codex P1-4, 7-sep-2026).
         *
         * 🔴 Cada `ALTER TABLE` va protegido por `PRAGMA table_info`: **SQLite no soporta
         * `ADD COLUMN IF NOT EXISTS`**, y un `ALTER` sobre una columna que ya existe revienta con
         * «duplicate column name» EN EL ARRANQUE — el crash-loop del que no se sale sin desinstalar,
         * y desinstalar borra `pending_payments`, o sea dinero ya cobrado y todavía sin registrar.
         * Las cuatro son nullable y sin default: aditivas puras, ninguna fila existente se toca.
         */
        val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }

                fun agregarColumnaSiFalta(columna: String, tipo: String) {
                    if (!columnaExiste("pending_payments", columna)) {
                        db.execSQL("ALTER TABLE pending_payments ADD COLUMN $columna $tipo")
                    }
                }

                agregarColumnaSiFalta("split_type", "TEXT")
                agregarColumnaSiFalta("paid_product_ids", "TEXT")
                agregarColumnaSiFalta("equal_parts_party_size", "INTEGER")
                agregarColumnaSiFalta("equal_parts_payed_for", "INTEGER")
            }
        }

        /**
         * v33 → v34 — cancelación segura y desenlace único del cobro remoto (N3 / H.3, 11-sep-2026).
         *
         *  - `remote_payment_requests`: `cancel_accepted_at`, `execution_started_at`, `final_emitted_at`
         *    (INTEGER, nulas). Las filas que ya existen quedan con las tres en NULL: nada se inventa
         *    sobre solicitudes que resolvió una versión anterior.
         *  - `payment_attempts`: `legacy_shadow INTEGER NOT NULL DEFAULT 0`, y TODAS las filas que ya
         *    existen se marcan `legacy_shadow = 1` — las escribió una versión anterior (la libreta
         *    SHADOW de 2.9.x, que no reservaba la terminal y cuyo PREPARANDO no prueba «no se cobró»).
         *
         * Aditiva e idempotente: cada `ALTER` va protegido por `PRAGMA table_info` (SQLite no tiene
         * `ADD COLUMN IF NOT EXISTS`, y un duplicado revienta en el arranque = crash-loop sobre
         * `pending_payments`). El marcado de las filas heredadas corre SÓLO cuando la columna se crea
         * aquí: una segunda pasada no puede marcar como heredada una fila que ya escribió el APK nuevo.
         * No toca `pending_payments` ni `pending_refunds`.
         */
        val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }

                for (columna in listOf("cancel_accepted_at", "execution_started_at", "final_emitted_at")) {
                    if (!columnaExiste("remote_payment_requests", columna)) {
                        db.execSQL("ALTER TABLE remote_payment_requests ADD COLUMN $columna INTEGER")
                    }
                }
                if (!columnaExiste("payment_attempts", "legacy_shadow")) {
                    db.execSQL("ALTER TABLE payment_attempts ADD COLUMN legacy_shadow INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE payment_attempts SET legacy_shadow = 1")
                }
            }
        }

        /**
         * v34 → v35 — checkpoint 2 del webhook como primer confirmador (16-sep-2026). Sólo columnas ADITIVAS:
         *  - `remote_payment_requests.attempt_link_version INTEGER NOT NULL DEFAULT 0` (N0: la capacidad del servidor
         *    que entregó la solicitud, persistida porque un duplicado entrega la ENTIDAD).
         *  - `payment_attempts.terminal_payment_request_id TEXT` (la solicitud del POS como columna; se RELLENA desde
         *    `payment_context_json` para las filas que ya existían — Gson lo escribe compacto y sin escapar ASCII, que es
         *    la misma forma en la que ya buscan `contarIntentosBloqueadores` y `descartarPreparandoDeSolicitud`),
         *    `server_payment_id TEXT`, `server_outcome TEXT`, `server_recorded_via TEXT`, `server_amount_cents INTEGER`,
         *    `server_tip_cents INTEGER`, `server_verdict_at INTEGER`, `server_winner_payment_id TEXT`, `server_checked_at INTEGER`,
         *    `server_check_count INTEGER NOT NULL DEFAULT 0`.
         * Las filas existentes quedan con los `server_*` en NULL/0: nada se inventa sobre
         * intentos que resolvió una versión anterior. Idempotente por `PRAGMA table_info` (SQLite no tiene
         * `ADD COLUMN IF NOT EXISTS`). No toca `pending_payments` ni `pending_refunds`.
         */
        val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }

                if (!columnaExiste("remote_payment_requests", "attempt_link_version")) {
                    db.execSQL("ALTER TABLE remote_payment_requests ADD COLUMN attempt_link_version INTEGER NOT NULL DEFAULT 0")
                }
                val rellenarSolicitud = !columnaExiste("payment_attempts", "terminal_payment_request_id")
                val columnas = listOf(
                    "terminal_payment_request_id TEXT",
                    "server_payment_id TEXT",
                    "server_outcome TEXT",
                    "server_recorded_via TEXT",
                    "server_amount_cents INTEGER",
                    "server_tip_cents INTEGER",
                    "server_verdict_at INTEGER",
                    "server_winner_payment_id TEXT",
                    "server_checked_at INTEGER",
                    "server_check_count INTEGER NOT NULL DEFAULT 0",
                )
                for (definicion in columnas) {
                    val nombre = definicion.substringBefore(' ')
                    if (!columnaExiste("payment_attempts", nombre)) {
                        db.execSQL("ALTER TABLE payment_attempts ADD COLUMN $definicion")
                    }
                }
                if (rellenarSolicitud) {
                    // Sólo la primera vez que nace la columna: el valor entre `"terminalPaymentRequestId":"` y la comilla
                    // siguiente; una cadena vacía o ausente queda NULL.
                    // `resto` = lo que sigue a la llave; el valor termina en la primera comilla de `resto`.
                    db.execSQL(
                        """UPDATE payment_attempts
                           SET terminal_payment_request_id = (
                               SELECT substr(resto, 1, instr(resto, '"') - 1) FROM (
                                   SELECT substr(payment_context_json,
                                                 instr(payment_context_json, '"terminalPaymentRequestId":"')
                                                 + length('"terminalPaymentRequestId":"')) AS resto
                               )
                           )
                           WHERE instr(payment_context_json, '"terminalPaymentRequestId":"') > 0
                           AND instr(payment_context_json, '"terminalPaymentRequestId":""') = 0"""
                    )
                }
            }
        }

        /**
         * v35 → v36 — Task 7 · fix 4 (17-sep-2026): la evidencia POSITIVA del servidor sobre un intento es DURABLE. Sólo dos
         * columnas ADITIVAS en `payment_attempts`: `server_processor_evidence TEXT` (único valor `'APPROVED'`) y
         * `server_processor_evidence_at INTEGER` (primera vez). Nacen NULL para todas las filas existentes: la migración NO infiere
         * evidencia (ni de un `server_outcome`, ni de un `host_approved`) — sólo la escriben S6/2xx a partir de ahora. Idempotente
         * por `PRAGMA table_info` (SQLite no tiene `ADD COLUMN IF NOT EXISTS`). No toca la bandeja ni las colas.
         */
        /**
         * 37: `server_veto` — el VETO del servidor, durable (Codex r5-4, 22-sep). Hasta la 36 sólo el dinero propio
         * (`server_processor_evidence`) sobrevivía al proceso; los otros tres avisos vivían en RAM y una respuesta
         * limpia ATRASADA podía liberar una venta que otra consulta ya había contradicho.
         */
        val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }
                if (!columnaExiste("payment_attempts", "server_veto")) {
                    db.execSQL("ALTER TABLE payment_attempts ADD COLUMN server_veto TEXT")
                }
            }
        }

        /**
         * 38: `server_answered_at` — la última vez que el servidor CONTESTÓ (2xx) por esta fila (Codex r8, P2-4, 22-sep).
         * `server_checked_at` es el turno de la recuperación y también se estampa tras un 401/403/404/5xx; como «el servidor
         * ya contestó» dejaba declarar sin red y podar una declaración tras un 503. Nace NULL: la migración NO infiere
         * respuestas de un `server_checked_at` viejo (no se sabe si fue 2xx). Idempotente por `PRAGMA table_info`.
         */
        val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }
                if (!columnaExiste("payment_attempts", "server_answered_at")) {
                    db.execSQL("ALTER TABLE payment_attempts ADD COLUMN server_answered_at INTEGER")
                }
            }
        }

        /** 🔴 Founder 25-sep: qué proceso abrió cada cobro — sólo un cobro VIVO de este proceso aparta el aparato. */
        val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.query("PRAGMA table_info(payment_attempts)").use { cursor ->
                    val indiceNombre = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (cursor.getString(indiceNombre) == "process_token") return
                    }
                }
                db.execSQL("ALTER TABLE payment_attempts ADD COLUMN process_token TEXT")
            }
        }

        /**
         * 42: familia de variantes en el catálogo guardado (`products`). Cuatro columnas TEXT nullable; las filas que ya había quedan
         * en NULL (cada producto sale suelto) hasta el siguiente refresco. Idempotente por `PRAGMA table_info`. Los nombres son los
         * de los `@ColumnInfo` de `ProductEntity`: si no coinciden, Room no abre la base (la deriva v23→v24 dejó terminales en bucle).
         */
        val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existentes = mutableSetOf<String>()
                db.query("PRAGMA table_info(products)").use { cursor ->
                    val indiceNombre = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) existentes += cursor.getString(indiceNombre)
                }
                for (columna in listOf("product_group_id", "product_group_name", "product_group_image_url", "variant_options_json")) {
                    if (columna !in existentes) db.execSQL("ALTER TABLE products ADD COLUMN $columna TEXT")
                }
            }
        }

        /**
         * 43: «Cobrar» sin red — la ÚNICA subida de base del proyecto. `products` gana `gtin` y `catalog_at`; `pending_payments` gana
         * la venta guardada; tabla nueva `cached_time_entry` (el checador guardado). Idempotente por `PRAGMA table_info` (SQLite no
         * tiene `ADD COLUMN IF NOT EXISTS`) y por `IF NOT EXISTS`. Los nombres, tipos y DEFAULT son los de las entidades (`43.json`):
         * si no coinciden, Room no abre la base (la deriva v23→v24 dejó terminales en bucle). Las filas que ya había quedan como
         * «ya mostrada» (`exito_mostrado = 1`), sin «Revisado» (`acknowledged = 0`) y sin diferencia (`requiere_revision = 0`).
         */
        fun migration43To44(context: android.content.Context): Migration = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_43_44.migrate(db)
                LegacyTablesImport.forContext(context).into(db)
            }
        }

        /** v44: sesiones y operaciones cripto durables; pertenencia legacy UNKNOWN. Sólo aditiva. */
        val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (table in listOf("pending_payments", "payment_attempts", "pending_refunds", "remote_payment_requests")) {
                    val columns = mutableSetOf<String>()
                    db.query("PRAGMA table_info($table)").use { cursor ->
                        val name = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) columns += cursor.getString(name)
                    }
                    for (definition in listOf("shift_membership TEXT NOT NULL DEFAULT 'UNKNOWN'", "local_shift_session_id TEXT", "cash_drawer_session_id TEXT") + if (table == "pending_payments") listOf("order_wire_request_json TEXT") else emptyList()) {
                        if (definition.substringBefore(' ') !in columns) db.execSQL("ALTER TABLE $table ADD COLUMN $definition")
                    }
                }
                db.execSQL("CREATE TABLE IF NOT EXISTS `sync_intents` (`id` TEXT NOT NULL, `venue_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `type` TEXT NOT NULL, `payload_json` TEXT NOT NULL, `status` TEXT NOT NULL DEFAULT 'PENDING', `error_code` TEXT, `message` TEXT, `result_json` TEXT, `created_at` INTEGER NOT NULL, `shift_membership` TEXT NOT NULL DEFAULT 'UNKNOWN', `local_shift_session_id` TEXT, `cash_drawer_session_id` TEXT, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_intents_venue_id_status_seq` ON `sync_intents` (`venue_id`, `status`, `seq`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_intents_venue_id_seq` ON `sync_intents` (`venue_id`, `seq`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `local_shift_sessions` (`local_session_id` TEXT NOT NULL, `venue_id` TEXT NOT NULL, `opening_kind` TEXT NOT NULL, `server_shift_id` TEXT, `cash_drawer_session_id` TEXT, `opening_operation_id` TEXT, `opening_request_json` TEXT, `opening_status` TEXT NOT NULL, `original_opened_at` TEXT NOT NULL, `starting_cash` TEXT, `opened_by_staff_id` TEXT NOT NULL, `close_operation_id` TEXT, `close_request_json` TEXT, `close_wire_request_json` TEXT, `closed_at_local` TEXT, `counted_cash` TEXT, `cash_reconciliation_action` TEXT, `closed_by_staff_id` TEXT, `local_status` TEXT NOT NULL, `open_slot` INTEGER, `close_status` TEXT NOT NULL, `claim_token` TEXT, `claimed_at` INTEGER, `lease_until` INTEGER, `opening_evidence_json` TEXT, `close_evidence_json` TEXT, `last_error` TEXT, `opening_disposition` TEXT, `remote_starting_cash` TEXT, `adoption_notice` TEXT, `adoption_accepted_at` INTEGER, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`local_session_id`))")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_local_shift_sessions_venue_id_open_slot` ON `local_shift_sessions` (`venue_id`, `open_slot`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_shift_sessions_venue_id_local_status_created_at_local_session_id` ON `local_shift_sessions` (`venue_id`, `local_status`, `created_at`, `local_session_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_shift_sessions_venue_id_opening_status_created_at_local_session_id` ON `local_shift_sessions` (`venue_id`, `opening_status`, `created_at`, `local_session_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_shift_sessions_venue_id_close_status_created_at_local_session_id` ON `local_shift_sessions` (`venue_id`, `close_status`, `created_at`, `local_session_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_shift_sessions_venue_id_server_shift_id` ON `local_shift_sessions` (`venue_id`, `server_shift_id`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `local_crypto_operations` (`idempotency_key` TEXT NOT NULL, `venue_id` TEXT NOT NULL, `staff_id` TEXT NOT NULL, `request_json` TEXT NOT NULL, `request_id` TEXT, `terminal_payment_request_id` TEXT, `shift_membership` TEXT NOT NULL DEFAULT 'UNKNOWN', `local_shift_session_id` TEXT, `cash_drawer_session_id` TEXT, `server_shift_id` TEXT, `emission_status` TEXT NOT NULL, `financial_status` TEXT, `financial_recorded` INTEGER, `operation_result_json` TEXT, `claim_token` TEXT, `claimed_at` INTEGER, `lease_until` INTEGER, `last_error` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`idempotency_key`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_crypto_operations_venue_id_local_shift_session_id_created_at_idempotency_key` ON `local_crypto_operations` (`venue_id`, `local_shift_session_id`, `created_at`, `idempotency_key`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_crypto_operations_venue_id_emission_status_created_at_idempotency_key` ON `local_crypto_operations` (`venue_id`, `emission_status`, `created_at`, `idempotency_key`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_crypto_operations_venue_id_request_id` ON `local_crypto_operations` (`venue_id`, `request_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_crypto_operations_venue_id_terminal_payment_request_id` ON `local_crypto_operations` (`venue_id`, `terminal_payment_request_id`)")
            }
        }

        val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun agregarColumnas(tabla: String, definiciones: List<String>) {
                    val existentes = mutableSetOf<String>()
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) existentes += cursor.getString(indiceNombre)
                    }
                    for (definicion in definiciones) {
                        if (definicion.substringBefore(' ') !in existentes) db.execSQL("ALTER TABLE $tabla ADD COLUMN $definicion")
                    }
                }
                agregarColumnas("products", listOf("gtin TEXT", "catalog_at TEXT"))
                agregarColumnas(
                    "pending_payments",
                    listOf(
                        "order_request_json TEXT",
                        "exito_mostrado INTEGER NOT NULL DEFAULT 1",
                        "acknowledged INTEGER NOT NULL DEFAULT 0",
                        "ticket_json TEXT",
                        "reloj_monotono_al_vender INTEGER",
                        "arranque_al_vender INTEGER",
                        "requiere_revision INTEGER NOT NULL DEFAULT 0",
                        "acknowledged_by TEXT",
                        "acknowledged_at INTEGER",
                    ),
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cached_time_entry` (`venue_id` TEXT NOT NULL, `staff_id` TEXT NOT NULL, " +
                        "`entry_id` TEXT NOT NULL, `status` TEXT NOT NULL, `clock_in_time` TEXT, `cached_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`venue_id`, `staff_id`))",
                )
            }
        }

        /**
         * 45 (B1, «ninguna duda de cobro sin salida», 21-oct; renumerada el 2-nov): `remote_payment_requests.execution_closed_at`
         * (cerrada para ejecución) y `payment_attempts.sdk_returned_at` (el SDK regresó). Dos columnas INTEGER nullable: las filas
         * que ya había nacen NULL — ninguna solicitud se da por cerrada y ningún SDK por regresado al actualizar (la app nueva es
         * otro proceso, así que esos intentos ya cuentan como cesados por su token). Toca dinero sólo por ADICIÓN: no reescribe
         * ninguna fila. Idempotente por `PRAGMA table_info`.
         *
         * D6 (2-nov), en la misma versión porque la v45 aún no se publica: `remote_payment_requests.durable_barrier_version`,
         * `INTEGER NOT NULL DEFAULT 0`. Toda solicitud que ya existe queda en 0, aunque sea reciente y tenga intentos rastreados:
         * su historia completa no está acreditada y una versión vieja pudo cobrar sin anotarlo.
         */
        val MIGRATION_44_45 = object : Migration(44, 45) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }
                if (!columnaExiste("remote_payment_requests", "execution_closed_at")) {
                    db.execSQL("ALTER TABLE remote_payment_requests ADD COLUMN execution_closed_at INTEGER")
                }
                if (!columnaExiste("payment_attempts", "sdk_returned_at")) {
                    db.execSQL("ALTER TABLE payment_attempts ADD COLUMN sdk_returned_at INTEGER")
                }
                // D6: sin backfill a propósito. Toda fila que ya existe queda en 0, también las recientes con intentos rastreados.
                if (!columnaExiste("remote_payment_requests", "durable_barrier_version")) {
                    db.execSQL("ALTER TABLE remote_payment_requests ADD COLUMN durable_barrier_version INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        /**
         * v46 (número de vinculación): cola de fotos/números y lista guardada; `verification_queue` (muerta) se borra. DDL copiado
         * de `46.json`. Nació como v45 en la rama y se renumeró el 3-nov al integrar la 2.15.0, que ya publicó SU v45 («ninguna
         * duda»): dos esquemas con el mismo número dejarían en crash-loop a las terminales. Idempotente por `IF NOT EXISTS`.
         */
        /**
         * v47 (D5): `pending_payments.card_nature` TEXT nullable. Sólo ADICIÓN, sin backfill: una fila de una cola vieja queda
         * NULL y se reproduce como hoy (crédito). Idempotente por `PRAGMA table_info`.
         */
        val MIGRATION_46_47 = object : Migration(46, 47) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existe = db.query("PRAGMA table_info(pending_payments)").use { cursor ->
                    val nombre = cursor.getColumnIndex("name")
                    generateSequence { if (cursor.moveToNext()) cursor.getString(nombre) else null }.any { it == "card_nature" }
                }
                if (!existe) db.execSQL("ALTER TABLE pending_payments ADD COLUMN card_nature TEXT")
            }
        }

        /**
         * v48 (motor propio, hito 1): la libreta del motor, `intentos` y `contadores`, con sus índices. DDL copiado de `48.json`.
         * Sólo agrega: ninguna otra tabla ni fila cambia. Idempotente por `IF NOT EXISTS`. Las columnas del folio (DP1) y la del
         * recibo del registro (arreglo r4) se agregaron aquí mismo, sin una 49: esta versión nunca salió a un aparato.
         */
        val MIGRATION_47_48 = object : Migration(47, 48) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `intentos` (`attemptId` TEXT NOT NULL, `operacion` TEXT NOT NULL, `venueId` TEXT NOT NULL, `importeCentavos` INTEGER NOT NULL, `vinculado` INTEGER NOT NULL, `posId` TEXT NOT NULL, `serieBlumon` TEXT NOT NULL, `ambiente` TEXT NOT NULL, `versionSdk` TEXT NOT NULL, `origen` TEXT NOT NULL, `estado` TEXT NOT NULL, `motivoNoSalio` TEXT, `reverso` TEXT NOT NULL, `pudoEntrar` INTEGER NOT NULL, `ultimoCodigoReverso` TEXT, `reporte` TEXT NOT NULL, `resultadoParaReportar` TEXT, `codigoParaReportar` TEXT, `horaObservadaIso` TEXT, `estadoEnServidor` TEXT, `origenDeLaAprobacion` TEXT, `vinculoAcreditadoPorPermiso` INTEGER NOT NULL, `reclamadoEnIso` TEXT, `parcialOperacion` INTEGER, `parcialImporteCentavos` INTEGER, `operationNumber` INTEGER, `autorizacion` TEXT, `evidenciaTardiaOperacion` INTEGER, `evidenciaTardiaAutorizacion` TEXT, `paymentId` TEXT, `operacionOriginal` TEXT, `codigo` TEXT, `leyenda` TEXT, `marca` TEXT, `medio` TEXT, `bin` TEXT, `ultimos4` TEXT, `paisEmisor` TEXT, `huellaTarjeta` TEXT, `huellaLectura` TEXT, `ksnBase` TEXT, `contadorUsado` INTEGER, `enviadoEnMs` INTEGER, `cortarAntesDeSalir` INTEGER NOT NULL, `procesoId` TEXT NOT NULL, `creadoEnMs` INTEGER NOT NULL, `actualizadoEnMs` INTEGER NOT NULL, `shiftMembership` TEXT, `localShiftSessionId` TEXT, `cashDrawerSessionId` TEXT, `serverShiftId` TEXT, `contextoJson` TEXT, `creadoEnParedMs` INTEGER, `registro` TEXT, `registroIntentos` INTEGER NOT NULL DEFAULT 0, `registroArriendoHastaMs` INTEGER, `reversoSalio` INTEGER NOT NULL DEFAULT 0, `lectorCierre` TEXT, `servidorEvidencia` TEXT, `servidorPagoId` TEXT, `registroRecibo` TEXT, PRIMARY KEY(`attemptId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intentos_operacionOriginal` ON `intentos` (`operacionOriginal`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intentos_reporte` ON `intentos` (`reporte`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intentos_huellaLectura` ON `intentos` (`huellaLectura`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `contadores` (`ksnBaseHex` TEXT NOT NULL, `siguiente` INTEGER NOT NULL, PRIMARY KEY(`ksnBaseHex`))")
            }
        }

        /**
         * v49 (hz:ee73fffa:D1): `pending_payments.proximo_intento_en`, la cita de cada venta. Sólo ADICIÓN: lo que ya estaba en la cola
         * queda en 0 y se intenta al arrancar, como hoy. Idempotente por `PRAGMA table_info`.
         */
        val MIGRATION_48_49 = object : Migration(48, 49) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existe = db.query("PRAGMA table_info(pending_payments)").use { cursor ->
                    val nombre = cursor.getColumnIndex("name")
                    generateSequence { if (cursor.moveToNext()) cursor.getString(nombre) else null }.any { it == "proximo_intento_en" }
                }
                if (!existe) db.execSQL("ALTER TABLE pending_payments ADD COLUMN proximo_intento_en INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v50 (motor propio, chip con NIP): `intentos.entrada` (por dónde entró la tarjeta) e `intentos.cierreDelChip` (cómo cerró el
         * chip), TEXT nullable. Sólo ADICIÓN, sin backfill: una fila de la 49 queda en NULL. Idempotente por `PRAGMA table_info`.
         */
        val MIGRATION_49_50 = object : Migration(49, 50) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(columna: String): Boolean {
                    db.query("PRAGMA table_info(intentos)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }

                for (columna in listOf("entrada", "cierreDelChip")) {
                    if (!columnaExiste(columna)) db.execSQL("ALTER TABLE `intentos` ADD COLUMN `$columna` TEXT")
                }
            }
        }

        /**
         * v51 (motor propio, meses sin intereses): `intentos.meses`, INTEGER nullable. Sólo ADICIÓN, sin backfill: una fila de la 50
         * queda en NULL, que es de contado. Idempotente por `PRAGMA table_info`.
         */
        val MIGRATION_50_51 = object : Migration(50, 51) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val columnas = db.query("PRAGMA table_info(intentos)").use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
                }
                if ("meses" !in columnas) db.execSQL("ALTER TABLE `intentos` ADD COLUMN `meses` INTEGER")
            }
        }

        /**
         * v52 (motor propio, débito o crédito): `intentos.tipoDeTarjeta`, TEXT nullable. Sólo ADICIÓN, sin backfill: una fila de la 51
         * queda en NULL. Idempotente por `PRAGMA table_info`.
         */
        val MIGRATION_51_52 = object : Migration(51, 52) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val columnas = db.query("PRAGMA table_info(intentos)").use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
                }
                if ("tipoDeTarjeta" !in columnas) db.execSQL("ALTER TABLE `intentos` ADD COLUMN `tipoDeTarjeta` TEXT")
            }
        }

        /** hz:47a60776:D2: las checadas por subir. */
        val MIGRATION_52_53 = object : Migration(52, 53) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `checadas_pendientes` (`llave` TEXT NOT NULL, `venue_id` TEXT NOT NULL, `venue_slug` TEXT, `staff_id` TEXT NOT NULL, `tipo` TEXT NOT NULL, `firma` TEXT NOT NULL, `ocurrio_at` INTEGER NOT NULL, `reloj_monotono` INTEGER, `arranque` INTEGER, `time_entry_id` TEXT, `llave_entrada` TEXT, `entrada_id` TEXT, `foto_persona` TEXT, `foto_persona_url` TEXT, `foto_lugar` TEXT, `foto_lugar_url` TEXT, `motivo_sin_foto` TEXT, `latitude` REAL, `longitude` REAL, `accuracy` REAL, `intentos` INTEGER NOT NULL DEFAULT 0, `proximo_intento_en` INTEGER NOT NULL DEFAULT 0, `primer_choque_en` INTEGER, `por_revisar` INTEGER NOT NULL DEFAULT 0, `codigo` TEXT, `mensaje` TEXT, PRIMARY KEY(`llave`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_checadas_pendientes_venue_id_staff_id` ON `checadas_pendientes` (`venue_id`, `staff_id`)")
            }
        }

        val MIGRATION_45_46 = object : Migration(45, 46) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `proof_of_sale_queue` (`idempotency_key` TEXT NOT NULL, `kind` TEXT NOT NULL, `venue_id` TEXT NOT NULL, `staff_id` TEXT NOT NULL, `payment_id` TEXT NOT NULL, `verification_id` TEXT, `slot` TEXT NOT NULL, `local_path` TEXT, `linking_number` TEXT, `ported_number` TEXT, `captured_at` INTEGER NOT NULL, `capture_seq` INTEGER NOT NULL, `capture_device_id` TEXT NOT NULL, `sync_status` TEXT NOT NULL, `claim_token` TEXT, `claimed_at` INTEGER, `retry_count` INTEGER NOT NULL, `permanent` INTEGER NOT NULL DEFAULT 0, `outcome` TEXT, `last_error` TEXT, `created_at` INTEGER NOT NULL, `venue_slug` TEXT, `photo_url` TEXT, PRIMARY KEY(`idempotency_key`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_proof_of_sale_queue_venue_id` ON `proof_of_sale_queue` (`venue_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_proof_of_sale_queue_payment_id` ON `proof_of_sale_queue` (`payment_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_proof_of_sale_queue_sync_status` ON `proof_of_sale_queue` (`sync_status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_proof_of_sale_queue_claim_token` ON `proof_of_sale_queue` (`claim_token`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `actionable_sale_cache` (`payment_id` TEXT NOT NULL, `venue_id` TEXT NOT NULL, `staff_id` TEXT NOT NULL, `verification_id` TEXT, `json` TEXT NOT NULL, `delivered_slots` TEXT NOT NULL DEFAULT '', `local_only` INTEGER NOT NULL DEFAULT 0, `cached_at` INTEGER NOT NULL, PRIMARY KEY(`payment_id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_actionable_sale_cache_venue_id` ON `actionable_sale_cache` (`venue_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_actionable_sale_cache_staff_id` ON `actionable_sale_cache` (`staff_id`)")
                db.execSQL("DROP TABLE IF EXISTS `verification_queue`")
            }
        }

        /**
         * 39: repara la marca que APARTA el aparato (Codex r17, P1, 23-sep). Desde la ronda 17 la marca va dentro de la
         * transacción del veredicto, pero una fila que la versión anterior escribió con un veredicto CON DINERO y sin marca ya
         * no vuelve a pasar por ahí (E2 no reaplica una DESCARTADA; E3 no consulta un RECORDED): al actualizar dejaba reservar
         * y autorizar otro cobro. Sólo datos, idempotente, antes de que la app pueda abrir la base. Mismo alcance que la marca
         * (AngelPay · SALE · no heredada); fuera de lo ya registrado, donde no aparta nada. Fechada desde el VEREDICTO: el
         * aviso sigue contando sus 72 h desde el dinero, igual que antes de la reparación.
         */
        /**
         * 40: `acknowledged_at` / `acknowledged_by` — quién confirmó con «Entendido» que un cobro dado por no cobrado SÍ pasó
         * (decisión del founder, 23-sep). Nacen NULL: nada se da por confirmado al actualizar. Idempotente por `PRAGMA table_info`.
         */
        val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }
                for (definicion in listOf("acknowledged_at INTEGER", "acknowledged_by TEXT")) {
                    val nombre = definicion.substringBefore(' ')
                    if (!columnaExiste("payment_attempts", nombre)) {
                        db.execSQL("ALTER TABLE payment_attempts ADD COLUMN $definicion")
                    }
                }
            }
        }

        val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """UPDATE payment_attempts
                       SET server_processor_evidence = 'APPROVED',
                           server_processor_evidence_at = COALESCE(server_processor_evidence_at, server_verdict_at, updated_at)
                       WHERE legacy_shadow = 0 AND processor = 'ANGELPAY' AND kind = 'SALE'
                         AND server_processor_evidence IS NULL
                         AND server_outcome IN ('RECORDED','SECOND_CAPTURE_EVIDENCE','REFERENCE_COLLISION_EVIDENCE','PENDING_EVIDENCE')
                         AND state NOT IN ('REGISTRADO','CERRADA')""",
                )
            }
        }

        val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun columnaExiste(tabla: String, columna: String): Boolean {
                    db.query("PRAGMA table_info($tabla)").use { cursor ->
                        val indiceNombre = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (cursor.getString(indiceNombre) == columna) return true
                        }
                    }
                    return false
                }
                for (definicion in listOf("server_processor_evidence TEXT", "server_processor_evidence_at INTEGER")) {
                    val nombre = definicion.substringBefore(' ')
                    if (!columnaExiste("payment_attempts", nombre)) {
                        db.execSQL("ALTER TABLE payment_attempts ADD COLUMN $definicion")
                    }
                }
            }
        }
    }
}
