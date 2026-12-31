package com.jaac.avoqado_tpv.core.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.jaac.avoqado_tpv.core.printer.TextoDelPie
import com.jaac.avoqado_tpv.core.printer.TextosDelPie
import com.jaac.avoqado_tpv.features.authentication.domain.models.StaffRole
import com.jaac.avoqado_tpv.features.modules.data.dto.VenueModuleDto
import com.jaac.avoqado_tpv.features.authentication.domain.models.VenueStatus
import com.jaac.avoqado_tpv.features.giftcards.data.LLAVE_DEL_ALMACEN
import com.jaac.avoqado_tpv.features.ordering.domain.ProductDisplayMode
import com.jaac.avoqado_tpv.features.payment.domain.model.CellularFailoverMode
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentLedgerMode
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Secure storage wrapper using EncryptedSharedPreferences
 *
 * Provides type-safe methods to store and retrieve sensitive data:
 * - Session tokens
 * - Auth context (venueId, staffId, permissions)
 * - Blumon credentials
 * - User preferences
 *
 * **Security Features:**
 * - AES256-GCM encryption for values
 * - AES256-SIV encryption for keys
 * - Hardware-backed keystore on supported devices
 * - Automatic key rotation
 *
 * **Usage:**
 * ```kotlin
 * @Inject lateinit var secureStorage: SecureStorage
 *
 * // Save token
 * secureStorage.saveToken("jwt_token_here")
 *
 * // Get token
 * val token = secureStorage.getToken()
 * ```
 *
 * @param context Application context (injected by Hilt)
 */
/**
 * D50: razón social y RFC del encabezado del ticket. [vacio] = no se imprime ninguno de los dos. [delEmisor] = vinieron del emisor
 * de Facturación (si no, de las columnas de siempre del negocio); no cambia lo que se imprime.
 */
/** [regimenFiscal] (hz:41d22374:D3): sólo del emisor de Facturación; con las columnas de siempre (RFC legacy) no hay régimen. */
data class DatosFiscalesDelTicket(
    val legalName: String?,
    val rfc: String?,
    val delEmisor: Boolean = false,
    val regimenFiscal: String? = null,
) {
    val vacio: Boolean get() = legalName == null && rfc == null

    companion object {
        val NINGUNO = DatosFiscalesDelTicket(null, null)
    }
}

@Singleton
class SecureStorage @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val PREFS_NAME = "avoqado_secure_prefs"

        // Auth keys
        private const val KEY_SESSION_TOKEN = "session_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_VENUE_ID = "venue_id"
        private const val KEY_RETIRADA = "terminal_retirada"
        private const val KEY_PIDE_PIN = "terminal_pide_pin"
        private const val KEY_SE_MUDA_A = "terminal_se_muda_a"

        /**
         * Device command identity and unacknowledged receipts survive the wipe; neither grants staff, venue or payment access.
         * hz:ece191fe:D2: el cobro con saldo sin confirmar tampoco se va: cada uno trae su sucursal, y sólo en ella se ve y se comprueba.
         */
        private val SOBREVIVEN_AL_BORRADO = listOf(KEY_SERIAL_NUMBER, "tpv_command_enrolled", "tpv_command_token", "tpv_command_inbox", LLAVE_DEL_ALMACEN)
        private const val KEY_VENUE_SLUG = "venue_slug"  // 📸 For Firebase Storage path: venues/{venueSlug}/verifications/
        private const val KEY_STAFF_ID = "staff_id"
        private const val KEY_FIRMA_DE_AUTOR = "firma_de_autor"
        private const val KEY_FIRMA_CHECADOR = "firma_checador"
        private const val KEY_STAFF_NAME = "staff_name"
        private const val KEY_STAFF_ROLE = "staff_role"  // 🔐 Staff role for refund authorization
        private const val KEY_PERMISSIONS = "permissions"
        private const val KEY_VENUE_LOGO = "venue_logo"
        private const val KEY_VENUE_NAME = "venue_name"
        private const val KEY_VENUE_LEGAL_NAME = "venue_legal_name"
        private const val KEY_VENUE_RFC = "venue_rfc"
        private const val KEY_VENUE_ADDRESS = "venue_address"
        private const val KEY_VENUE_CITY = "venue_city"
        private const val KEY_VENUE_STATE = "venue_state"
        private const val KEY_VENUE_ZIP = "venue_zip"
        private const val KEY_VENUE_TYPE = "venue_type"
        private const val KEY_VENUE_STATUS = "venue_status"
        private const val KEY_LOYALTY_ACTIVE = "loyalty_active"  // Toast/Square pattern
        private const val KEY_MASTER_LOGIN = "is_master_login"  // 🔐 Master TOTP bypass flag
        private const val KEY_STAFF_PIN = "staff_pin"  // 🔐 Staff PIN para volver a pedir su sesión en el reloj checador (`AuthRepository.comprobarMiPin`)

        // Blumon keys
        private const val KEY_BLUMON_MERCHANT_ID = "blumon_merchant_id"
        private const val KEY_BLUMON_TERMINAL_ID = "blumon_terminal_id"
        private const val KEY_BLUMON_USERNAME = "blumon_username"
        private const val KEY_BLUMON_PASSWORD = "blumon_password"
        private const val KEY_BLUMON_LAST_INIT_TIMESTAMP = "blumon_last_init_timestamp"
        private const val KEY_BLUMON_LAST_INIT_POS_ID = "blumon_last_init_pos_id"
        private const val KEY_BLUMON_LAST_INIT_SERIAL = "blumon_last_init_serial"
        private const val KEY_BLUMON_LAST_INIT_ENVIRONMENT = "blumon_last_init_environment"
        private const val KEY_BLUMON_LAST_INIT_CACHE_VERSION = "blumon_last_init_cache_version"

        // Settings keys
        private const val KEY_LAST_SYNC_TIMESTAMP = "last_sync_timestamp"
        private const val KEY_IS_OFFLINE_MODE = "is_offline_mode"
        private const val KEY_SELECTED_LANGUAGE = "selected_language"
        private const val KEY_IS_DARK_MODE = "is_dark_mode"
        private const val KEY_RECUADRO_POR_PAGAR_VISTO = "recuadro_por_pagar_visto_"
        private const val KEY_ORDERING_PRODUCT_DISPLAY_MODE = "ordering_product_display_mode"

        // Terminal activation keys
        private const val KEY_SERIAL_NUMBER = "serial_number"
        private const val KEY_TERMINAL_ID = "terminal_id"  // Server-assigned terminal ID
        private const val KEY_VENUE_TIMEZONE = "venue_timezone"  // Venue timezone for datetime display

        // TPV Settings keys (configurable payment flow screens)
        private const val KEY_TPV_SHOW_REVIEW = "tpv_show_review"
        private const val KEY_TPV_SHOW_TIP = "tpv_show_tip"
        private const val KEY_TPV_SHOW_RECEIPT = "tpv_show_receipt"
        private const val KEY_TPV_DEFAULT_TIP = "tpv_default_tip"
        private const val KEY_TPV_TIP_SUGGESTIONS = "tpv_tip_suggestions"
        private const val KEY_TPV_REQUIRE_PIN = "tpv_require_pin"
        // Step 4: Sale Verification settings
        private const val KEY_TPV_SHOW_VERIFICATION = "tpv_show_verification"
        private const val KEY_TPV_REQUIRE_VERIFICATION_PHOTO = "tpv_require_verification_photo"
        private const val KEY_TPV_REQUIRE_VERIFICATION_BARCODE = "tpv_require_verification_barcode"
        private const val KEY_ENABLE_SHIFTS = "enable_shifts"
        private const val KEY_REQUIRE_SERVER_FOR_CARD = "require_server_for_card_payment"
        // Attendance verification (clock-in/out with selfie + GPS)
        private const val KEY_TPV_REQUIRE_CLOCK_IN_PHOTO = "tpv_require_clock_in_photo"
        private const val KEY_TPV_REQUIRE_CLOCK_OUT_PHOTO = "tpv_require_clock_out_photo"
        // Session security: require active clock-in to access system
        private const val KEY_TPV_REQUIRE_CLOCK_IN_TO_LOGIN = "tpv_require_clock_in_to_login"

        // Terminal state keys (persisted across app restarts)
        private const val KEY_IS_LOCKED = "is_locked"
        private const val KEY_LOCK_REASON = "lock_reason"
        private const val KEY_LOCK_MESSAGE = "lock_message"
        private const val KEY_LOCKED_BY = "locked_by"
        private const val KEY_IS_IN_MAINTENANCE = "is_in_maintenance"
        private const val KEY_MAINTENANCE_REASON = "maintenance_reason"
        private const val KEY_MAINTENANCE_INITIATED_BY = "maintenance_initiated_by"
        private const val KEY_SUCURSAL_SUSPENDIDA = "sucursal_suspendida_id"

        // Kiosk mode keys (self-service terminal)
        private const val KEY_IS_KIOSK_MODE = "is_kiosk_mode"
        private const val KEY_KIOSK_VENUE_ID = "kiosk_venue_id"
        private const val KEY_KIOSK_TIPS_ENABLED = "kiosk_tips_enabled"
        private const val KEY_KIOSK_REVIEW_ENABLED = "kiosk_review_enabled"
        private const val KEY_KIOSK_VERIFICATION_ENABLED = "kiosk_verification_enabled"
        private const val KEY_TPV_KIOSK_MODE_ENABLED = "tpv_kiosk_mode_enabled"
        private const val KEY_TPV_KIOSK_DEFAULT_MERCHANT_ID = "tpv_kiosk_default_merchant_id"

        // Home screen button visibility keys
        private const val KEY_TPV_SHOW_QUICK_PAYMENT = "tpv_show_quick_payment"
        private const val KEY_TPV_SHOW_ORDER_MANAGEMENT = "tpv_show_order_management"
        private const val KEY_TPV_SHOW_REPORTS = "tpv_show_reports"
        private const val KEY_TPV_SHOW_PAYMENTS = "tpv_show_payments"
        private const val KEY_TPV_SHOW_SUPPORT = "tpv_show_support"
        private const val KEY_TPV_SHOW_GOALS = "tpv_show_goals"

        // Crypto payment option (B4Bit integration)
        private const val KEY_TPV_SHOW_CRYPTO_OPTION = "tpv_show_crypto_option"
        // AngelPay SDK rollout
        private const val KEY_TPV_ANGELPAY_SDK_ENABLED = "tpv_angelpay_sdk_enabled"
        private const val KEY_TPV_ANGELPAY_SDK_FALLBACK_ENABLED = "tpv_angelpay_sdk_fallback_enabled"
        // Phase 0: Cellular failover rollout controls
        private const val KEY_TPV_CELLULAR_FAILOVER_MODE = "tpv_cellular_failover_mode"
        private const val KEY_TPV_CELLULAR_FAILOVER_BAD_READINGS_THRESHOLD = "tpv_cellular_failover_bad_readings_threshold"
        private const val KEY_TPV_CELLULAR_FAILOVER_COOLDOWN_SECONDS = "tpv_cellular_failover_cooldown_seconds"
        private const val KEY_TPV_CELLULAR_FAILOVER_MIN_CELL_HOLD_SECONDS = "tpv_cellular_failover_min_cell_hold_seconds"
        // La libreta (write-ahead payment ledger) rollout flag
        private const val KEY_TPV_PAYMENT_LEDGER_MODE = "tpv_payment_ledger_mode"
        // Restaurant mode (Mesas module entry point)
        private const val KEY_TPV_RESTAURANT_MODE = "tpv_restaurant_mode_enabled"
        // Server-owned effective cash-reconciliation capability
        private const val KEY_TPV_CASH_RECONCILIATION = "tpv_cash_reconciliation_enabled"
        // True while a local-first restaurantModeEnabled write hasn't been
        // confirmed synced to the backend yet — see getRestaurantModePendingSync().
        private const val KEY_TPV_RESTAURANT_MODE_PENDING_SYNC = "tpv_restaurant_mode_pending_sync"

        // Module cache keys
        private const val KEY_CACHED_MODULES = "cached_modules"

        // AngelPay credentials (Nexgo N86 app-to-app integration)
        private const val KEY_ANGELPAY_EMAIL = "angelpay_email"
        private const val KEY_ANGELPAY_PASSWORD = "angelpay_password"
        private const val KEY_ANGELPAY_AFFILIATION = "angelpay_affiliation"
        private const val KEY_ANGELPAY_COMMERCE_TOKEN = "angelpay_commerce_token"

        /**
         * D50: la razón social y el RFC del ticket van en UN valor con el negocio al que pertenecen. En llaves separadas, un
         * reinicio o una lectura a medias los cruzaba con la marca de otro negocio (Codex mac r3 y r4 del encargo 1df453).
         * `venue_legal_name`/`venue_rfc` (main) y `venue_fiscal_de` (un APK del PR #79) no dicen de quién son: ya no se leen.
         */
        private const val KEY_DATOS_FISCALES = "datos_fiscales_del_ticket"

        /** D50: UNA lectura; sólo se dan al ticket de ESE negocio. Sin negocio, de otro, o roto: no se imprime nada. */
        internal fun leerDatosFiscales(prefs: SharedPreferences, venueIdDelTicket: String?): DatosFiscalesDelTicket {
            // Codex r2 #6: si esa entrada cifrada se dañó, EncryptedSharedPreferences lanza al descifrarla: el ticket sale sin
            // razón social ni RFC (no truena) y el siguiente refresco la reemplaza.
            val guardado = runCatching { prefs.getString(KEY_DATOS_FISCALES, null) }.getOrNull()
            if (guardado == null || venueIdDelTicket.isNullOrBlank()) return DatosFiscalesDelTicket.NINGUNO
            val json = runCatching { JsonParser.parseString(guardado).asJsonObject }.getOrNull() ?: return DatosFiscalesDelTicket.NINGUNO
            if (json.texto("venueId") != venueIdDelTicket) return DatosFiscalesDelTicket.NINGUNO
            val delEmisor = json.get("delEmisor")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true
            return DatosFiscalesDelTicket(json.texto("legalName"), json.texto("rfc"), delEmisor, json.texto("regimenFiscal"))
        }

        private fun JsonObject.texto(llave: String): String? =
            get(llave)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }

        /** Codex r1 #2: un salto de línea en la razón social no puede inventar otro renglón en el papel (p. ej. otro «RFC: …»). */
        private fun enUnRenglon(texto: String?): String? = texto?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }

        /**
         * D50: UN `putString` con el negocio adentro; en el mismo editor se olvidan las llaves sin dueño de versiones anteriores.
         * [delEmisor] = vino del emisor de Facturación (no de las columnas de siempre): sólo ése se conserva si el SERVIDOR no
         * manda `receiptInfo` (Codex r1 #6).
         */
        internal fun escribirDatosFiscales(
            editor: SharedPreferences.Editor, venueId: String, legalName: String?, rfc: String?, delEmisor: Boolean,
            regimenFiscal: String? = null,
        ): SharedPreferences.Editor {
            val valor = JsonObject().apply {
                addProperty("venueId", venueId)
                addProperty("legalName", enUnRenglon(legalName))
                addProperty("rfc", enUnRenglon(rfc))
                addProperty("delEmisor", delEmisor)
                addProperty("regimenFiscal", enUnRenglon(regimenFiscal))
            }
            return editor.putString(KEY_DATOS_FISCALES, valor.toString()).remove(KEY_VENUE_LEGAL_NAME).remove(KEY_VENUE_RFC)
        }

        /** hz:41d22374:D2: los bloques «Texto» del Diseño del ticket, en UN valor con su negocio adentro, como los fiscales (D50). */
        private const val KEY_TEXTOS_DEL_PIE = "textos_del_pie_del_ticket"

        /** null = nunca se bajaron para ESE negocio (o el valor se dañó): el ticket sale con «Gracias por su compra». */
        internal fun leerTextosDelPie(prefs: SharedPreferences, venueIdDelTicket: String?): List<TextoDelPie>? {
            val guardado = runCatching { prefs.getString(KEY_TEXTOS_DEL_PIE, null) }.getOrNull()
            if (guardado == null || venueIdDelTicket.isNullOrBlank()) return null
            val json = runCatching { JsonParser.parseString(guardado).asJsonObject }.getOrNull() ?: return null
            if (json.texto("venueId") != venueIdDelTicket) return null
            return TextosDelPie.deLaRespuesta(json.get("layout"))
        }

        internal fun escribirTextosDelPie(
            editor: SharedPreferences.Editor, venueId: String, textos: List<TextoDelPie>,
        ): SharedPreferences.Editor {
            val valor = JsonObject().apply {
                addProperty("venueId", venueId)
                add("layout", TextosDelPie.comoLayout(textos))
            }
            return editor.putString(KEY_TEXTOS_DEL_PIE, valor.toString())
        }
    }

    /**
     * Master key for encryption
     * Uses AES256-GCM scheme with hardware-backed keystore when available
     */
    private val masterKey: MasterKey by lazy {
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
    }

    /**
     * Encrypted SharedPreferences instance
     * Keys and values are encrypted using AES256
     *
     * **Corruption Handling:**
     * If EncryptedSharedPreferences becomes corrupted (device key change, factory reset),
     * we delete the corrupted storage and create a fresh one.
     * This is safer than crashing the app.
     *
     * Pattern used by Square POS: Graceful degradation > Hard crashes
     */
    private val encryptedPrefs: SharedPreferences by lazy {
        try {
            createEncryptedPreferences()
        } catch (e: Exception) {
            Timber.e(e, "🔥 Encrypted storage corrupted - attempting recovery")

            // Delete corrupted storage files
            try {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().clear().commit()
                context.deleteSharedPreferences(PREFS_NAME)
                Timber.d("✅ Corrupted storage deleted")
            } catch (deleteError: Exception) {
                Timber.e(deleteError, "Failed to delete corrupted storage")
            }

            // Attempt to recreate
            try {
                val fresh = createEncryptedPreferences()
                Timber.d("✅ Fresh encrypted storage created after corruption")
                fresh
            } catch (recreateError: Exception) {
                Timber.e(recreateError, "💥 Cannot recover from storage corruption")
                throw SecurityException("Cannot initialize secure storage after corruption recovery attempt", recreateError)
            }
        }
    }

    /** El mismo archivo por debajo del cifrado. Sólo para borrar ([vaciar]): nada de aquí se entiende. */
    private val sinDescifrar: SharedPreferences by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    /**
     * Create EncryptedSharedPreferences instance
     *
     * Separated into method for corruption recovery logic
     */
    private fun createEncryptedPreferences(): SharedPreferences {
        return EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        ).also(::terminarLaMudanza)
    }

    /**
     * hz:4c6cc82a:D18: la terminal pasa a [venueId] la próxima vez que se abra la app. No se borra aquí: en este proceso, una descarga de la
     * anterior que conteste después volvería a guardar lo suyo.
     */
    fun mudarAlReabrir(venueId: String) {
        if (encryptedPrefs.edit().putString(KEY_SE_MUDA_A, venueId).commit()) return
        encryptedPrefs.edit().remove(KEY_SE_MUDA_A).apply() // en la memoria sí quedó: la siguiente escritura la guardaría y se pasaría sola al abrir
        error("Could not save the new venue")
    }

    /** El borrado falló al abrir la app: volver a abrirla sola daría lo mismo, una y otra vez. Se queda en «Activar Terminal», donde el código lo intenta otra vez. */
    @Volatile var mudanzaFallida = false
        private set

    /** El proceso nuevo borra lo de la anterior al abrir el almacén, antes de que nadie lo lea. */
    internal fun terminarLaMudanza(prefs: SharedPreferences) {
        runCatching { prefs.getString(KEY_SE_MUDA_A, null)?.let { vaciar(prefs, it) } }
            .onFailure {
                mudanzaFallida = true
                // La marca vale para lo que se revisó antes de cerrar la app: si sigue vendiendo en la anterior, hay que revisar otra vez.
                runCatching { prefs.edit().remove(KEY_SE_MUDA_A).commit() }
                Timber.e(it, "❌ [Retiro] No se pudo terminar la mudanza")
            }
    }

    // ========== Session Management ==========

    /**
     * Save authentication token
     * @param token JWT token from backend
     */
    fun saveToken(token: String) {
        encryptedPrefs.edit().putString(KEY_SESSION_TOKEN, token).apply()
        Timber.d("Session token saved securely")
    }

    /**
     * Get authentication token
     * @return JWT token or null if not authenticated
     */
    fun getToken(): String? {
        return encryptedPrefs.getString(KEY_SESSION_TOKEN, null)
    }

    /**
     * Guarda el token y el refresh token de una sesión nueva en UNA escritura: quien lea los dos (la marca de cada petición,
     * D19) ve la sesión vieja o la nueva, nunca el refresh de una con el token de la otra (Codex r2 #1, «Cambiar Empleado»).
     * hz:14c40593:D7: con ellos va [firmaDeAutor] (de quién es y la firma); sin ella (SERVIDOR anterior) se borra la de la sesión pasada.
     * hz:47a60776:D2: igual [firmaChecador].
     */
    @Synchronized // con [marcarRetirada]: o la ve aquí, o la marca se escribe después
    fun saveSessionTokens(
        accessToken: String, refreshToken: String, firmaDeAutor: Pair<String, String>? = null, firmaChecador: Pair<String, String>? = null,
    ) {
        encryptedPrefs.edit().putString(KEY_SESSION_TOKEN, accessToken).putString(KEY_REFRESH_TOKEN, refreshToken)
            .putString(KEY_FIRMA_DE_AUTOR, firmaDeAutor?.let { (staffId, firma) -> "$staffId|$firma" })
            .putString(KEY_FIRMA_CHECADOR, firmaChecador?.let { (staffId, firma) -> "$staffId|$firma" })
            .apply { if (!estaRetirada()) remove(KEY_PIDE_PIN) }.apply() // hz:44e1b3e6:D1: un PIN que contestó después del retiro no vale como entrada
        Timber.d("Session tokens saved securely")
    }

    /**
     * hz:14c40593:D7: la firma que el SERVIDOR dio al entrar esta persona con su PIN. Viaja con lo que hace sin red en Mesas, para que quede
     * a su nombre y con su permiso aunque lo suba la sesión de otra. No sirve para entrar.
     * `null` si no es de quien está adentro: una app anterior no la conoce, así que si se regresa de versión y entra otra persona, aquí
     * sigue la de la primera al volver a actualizar.
     */
    fun getFirmaDeAutor(): String? = firmaDeQuienEstaAdentro(KEY_FIRMA_DE_AUTOR)

    /**
     * hz:47a60776:D2: la que el SERVIDOR dio al entrar con su PIN para registrar SUS checadas. Viaja con cada una y por eso suben días después,
     * sin sesión y sin guardar el PIN. No sirve para entrar. `null` igual que [getFirmaDeAutor].
     */
    fun getFirmaChecador(): String? = firmaDeQuienEstaAdentro(KEY_FIRMA_CHECADOR)

    private fun firmaDeQuienEstaAdentro(llave: String): String? =
        encryptedPrefs.getString(llave, null)?.split('|')?.takeIf { it.size == 2 && it[0] == getStaffId() }?.get(1)

    /**
     * Get refresh token
     * @return Refresh token or null if not available
     */
    fun getRefreshToken(): String? {
        return encryptedPrefs.getString(KEY_REFRESH_TOKEN, null)
    }

    /**
     * Check if user is authenticated
     * @return true if session token exists
     */
    fun isAuthenticated(): Boolean {
        return getToken() != null
    }

    /**
     * hz:44e1b3e6:D1: ¿la app abre en Inicio? Después de retirarla, nadie entra sin su PIN aunque se haya guardado la sesión para subir lo
     * pendiente ([marcarRetirada]).
     */
    fun abreEnInicio(): Boolean = isAuthenticated() && !encryptedPrefs.getBoolean(KEY_PIDE_PIN, false)

    /**
     * Clear authentication session
     * Removes token and auth context
     *
     * ⚠️ IMPORTANT: venueId, venueSlug, and venueStatus are NOT cleared because they're part of device activation,
     * not user session. The device remains activated to the venue even after logout.
     * Only the staff member's session (token, refreshToken, staffId, name, permissions) is cleared.
     */
    fun clearSession() {
        encryptedPrefs.edit().apply {
            remove(KEY_SESSION_TOKEN)
            remove(KEY_REFRESH_TOKEN)
            remove(KEY_FIRMA_DE_AUTOR)
            remove(KEY_FIRMA_CHECADOR)
            // DO NOT remove KEY_VENUE_ID, KEY_VENUE_SLUG, or KEY_VENUE_STATUS - device activation persists across logout!
            remove(KEY_STAFF_ID)
            remove(KEY_STAFF_NAME)
            remove(KEY_STAFF_ROLE)
            remove(KEY_PERMISSIONS)
            remove(KEY_MASTER_LOGIN)  // 🔐 Clear master login flag on logout
            remove(KEY_STAFF_PIN)  // 🔐 Clear stored PIN on logout
        }.apply()
        Timber.d("Session cleared (venueId, venueSlug, and venueStatus preserved for device activation)")
    }

    // ========== Auth Context ==========

    /**
     * Save venue ID for multi-tenant isolation
     * @param venueId Venue identifier
     */
    fun saveVenueId(venueId: String) {
        // hz:4c6cc82a:D12: si la reactivan en otro negocio antes de acabar de subir, la sesión del anterior no pasa al nuevo.
        if (estaRetirada() && venueId != getVenueId()) clearAll()
        val cambia = venueId != getVenueId()
        encryptedPrefs.edit().putString(KEY_VENUE_ID, venueId).remove(KEY_RETIRADA).remove(KEY_SE_MUDA_A)
            // hz:4c6cc82a:D18: con la sesión de otra sucursal nadie abre en Inicio. Y sus funciones no son las de ésta (salir ya no las borra).
            .apply { if (cambia) putBoolean(KEY_PIDE_PIN, true).remove(KEY_CACHED_MODULES) }
            .commit() // al reactivarla el proceso muere enseguida
    }

    /**
     * hz:4c6cc82a:D12: Avoqado la retiró. Mientras sube lo guardado, la sucursal y la sesión siguen aquí, pero nadie trabaja en ella, tampoco
     * al abrirla sin internet. La quita volver a activarla ([saveVenueId]); el PIN, hasta que alguien entre ([abreEnInicio]).
     */
    @Synchronized
    fun marcarRetirada() {
        encryptedPrefs.edit().putBoolean(KEY_RETIRADA, true).putBoolean(KEY_PIDE_PIN, true).commit()
    }

    fun estaRetirada(): Boolean = encryptedPrefs.getBoolean(KEY_RETIRADA, false)

    /**
     * Get current venue ID
     * @return Venue ID or null if not set
     */
    fun getVenueId(): String? {
        return encryptedPrefs.getString(KEY_VENUE_ID, null)
    }

    /**
     * Save venue slug for Firebase Storage path organization
     *
     * 📸 Used for verification photo uploads:
     * Path: venues/{venueSlug}/verifications/{date}/{orderName}.jpg
     *
     * @param slug Venue slug (e.g., "avoqado-full")
     */
    fun saveVenueSlug(slug: String) {
        encryptedPrefs.edit().putString(KEY_VENUE_SLUG, slug).apply()
        Timber.d("📸 Venue slug saved: $slug")
    }

    /**
     * Get current venue slug
     *
     * 📸 Used for Firebase Storage path: venues/{venueSlug}/verifications/
     *
     * @return Venue slug or null if not set
     */
    fun getVenueSlug(): String? {
        return encryptedPrefs.getString(KEY_VENUE_SLUG, null)
    }

    /**
     * Save staff member ID
     * @param staffId Staff identifier
     */
    fun saveStaffId(staffId: String) {
        encryptedPrefs.edit().putString(KEY_STAFF_ID, staffId).apply()
    }

    /**
     * Get current staff ID
     * @return Staff ID or null if not set
     */
    fun getStaffId(): String? {
        return encryptedPrefs.getString(KEY_STAFF_ID, null)
    }

    /**
     * Save staff member name
     * @param name Staff display name
     */
    fun saveStaffName(name: String) {
        encryptedPrefs.edit().putString(KEY_STAFF_NAME, name).apply()
    }

    /**
     * Get current staff name
     * @return Staff name or null if not set
     */
    fun getStaffName(): String? {
        return encryptedPrefs.getString(KEY_STAFF_NAME, null)
    }

    /**
     * Save staff role for refund authorization
     *
     * 🔐 Required for role-based access control:
     * - Only SUPERADMIN, OWNER, ADMIN can process refunds
     * - Role persists with session, cleared on logout
     *
     * @param role StaffRole enum value
     */
    fun saveRole(role: StaffRole) {
        encryptedPrefs.edit().putString(KEY_STAFF_ROLE, role.name).apply()
        Timber.d("🔐 Staff role saved: ${role.name}")
    }

    /**
     * Get current staff role
     *
     * Used for refund authorization checks.
     * Returns null if not authenticated.
     *
     * @return StaffRole enum or null if not set
     */
    fun getRole(): StaffRole? {
        val roleStr = encryptedPrefs.getString(KEY_STAFF_ROLE, null)
        return roleStr?.let {
            try {
                StaffRole.fromString(it)
            } catch (e: IllegalArgumentException) {
                Timber.w(e, "Unknown role stored: $it")
                null
            }
        }
    }

    /**
     * El logo del negocio [venueId]; null = no tiene. hz:23711749:D1: va con su negocio adentro, en una sola escritura (como los datos
     * fiscales): si la terminal cambia de negocio en ese momento, o se apaga, [getVenueLogo] no da el de otro.
     */
    fun saveVenueLogo(venueId: String, logoUrl: String?) {
        encryptedPrefs.edit().putString(KEY_VENUE_LOGO, "$venueId\n${logoUrl.orEmpty()}").apply()
    }

    /**
     * @return la dirección del logo del negocio en el que está la terminal, o null. Lo que guardó una versión anterior no dice de qué
     * negocio es: no sale hasta que lleguen otra vez los datos del negocio (al entrar o al abrir el Inicio).
     */
    fun getVenueLogo(): String? {
        val venueId = getVenueId() ?: return null
        return encryptedPrefs.getString(KEY_VENUE_LOGO, null)?.takeIf { it.startsWith("$venueId\n") }?.substringAfter('\n')?.takeIf { it.isNotBlank() }
    }

    /**
     * Save venue name
     * @param name Venue name (cached for UI display)
     */
    fun saveVenueName(name: String) {
        encryptedPrefs.edit().putString(KEY_VENUE_NAME, name).apply()
    }

    /**
     * Get cached venue name
     * @return Venue name or null if not set
     */
    fun getVenueName(): String? {
        return encryptedPrefs.getString(KEY_VENUE_NAME, null)
    }

    /**
     * D50: la razón social y el RFC del ticket del negocio [venueId], en UNA escritura. Sólo la llama `AuthRepository`.
     * `apply()` basta: es una sola llave, así que en disco queda el valor de antes o el nuevo, entero, y cada uno dice de qué
     * negocio es. Si el disco no alcanzara a guardarlo, sale el anterior (sólo si es del negocio del ticket) o nada.
     */
    fun guardarDatosFiscales(venueId: String, datos: DatosFiscalesDelTicket) {
        escribirDatosFiscales(encryptedPrefs.edit(), venueId, datos.legalName, datos.rfc, datos.delEmisor, datos.regimenFiscal).apply()
    }

    /** D50: la razón social y el RFC que imprime un ticket del negocio [venueIdDelTicket]. Una llamada por ticket. */
    fun datosFiscalesDelTicket(venueIdDelTicket: String?): DatosFiscalesDelTicket =
        leerDatosFiscales(encryptedPrefs, venueIdDelTicket)

    /** hz:41d22374:D2: los textos del pie del negocio [venueId]. Sólo la llama `AuthRepository`, como [guardarDatosFiscales]. */
    fun guardarTextosDelPie(venueId: String, textos: List<TextoDelPie>) {
        escribirTextosDelPie(encryptedPrefs.edit(), venueId, textos).apply()
    }

    /** hz:41d22374:D2: los textos que imprime al pie un ticket del negocio [venueIdDelTicket]; null = nunca bajaron. */
    fun textosDelPie(venueIdDelTicket: String?): List<TextoDelPie>? = leerTextosDelPie(encryptedPrefs, venueIdDelTicket)

    /**
     * Save venue address
     * @param address Venue address
     */
    fun saveVenueAddress(address: String?) {
        if (address != null) {
            encryptedPrefs.edit().putString(KEY_VENUE_ADDRESS, address).apply()
        } else {
            encryptedPrefs.edit().remove(KEY_VENUE_ADDRESS).apply()
        }
    }

    /**
     * Get venue address
     * @return Venue address or null if not set
     */
    fun getVenueAddress(): String? {
        return encryptedPrefs.getString(KEY_VENUE_ADDRESS, null)
    }

    /**
     * Save venue city
     * @param city Venue city
     */
    fun saveVenueCity(city: String?) {
        if (city != null) {
            encryptedPrefs.edit().putString(KEY_VENUE_CITY, city).apply()
        } else {
            encryptedPrefs.edit().remove(KEY_VENUE_CITY).apply()
        }
    }

    /**
     * Get venue city
     * @return Venue city or null if not set
     */
    fun getVenueCity(): String? {
        return encryptedPrefs.getString(KEY_VENUE_CITY, null)
    }

    /**
     * Save venue state
     * @param state Venue state
     */
    fun saveVenueState(state: String?) {
        if (state != null) {
            encryptedPrefs.edit().putString(KEY_VENUE_STATE, state).apply()
        } else {
            encryptedPrefs.edit().remove(KEY_VENUE_STATE).apply()
        }
    }

    /**
     * Get venue state
     * @return Venue state or null if not set
     */
    fun getVenueState(): String? {
        return encryptedPrefs.getString(KEY_VENUE_STATE, null)
    }

    /**
     * Save venue zip code
     * @param zipCode Venue zip code
     */
    fun saveVenueZipCode(zipCode: String?) {
        if (zipCode != null) {
            encryptedPrefs.edit().putString(KEY_VENUE_ZIP, zipCode).apply()
        } else {
            encryptedPrefs.edit().remove(KEY_VENUE_ZIP).apply()
        }
    }

    /**
     * Get venue zip code
     * @return Venue zip code or null if not set
     */
    fun getVenueZipCode(): String? {
        return encryptedPrefs.getString(KEY_VENUE_ZIP, null)
    }

    /**
     * Save venue type
     * @param type Venue type (RESTAURANT, BAR, CAFE, FAST_FOOD, RETAIL_STORE, etc.)
     */
    fun saveVenueType(type: String?) {
        if (type != null) {
            encryptedPrefs.edit().putString(KEY_VENUE_TYPE, type).apply()
        } else {
            encryptedPrefs.edit().remove(KEY_VENUE_TYPE).apply()
        }
    }

    /**
     * Get venue type
     * @return Venue type or null if not set
     */
    fun getVenueType(): String? {
        return encryptedPrefs.getString(KEY_VENUE_TYPE, null)
    }

    // ========== Venue Status ==========

    /**
     * Save venue status
     * @param status VenueStatus enum value
     */
    fun saveVenueStatus(status: VenueStatus) {
        encryptedPrefs.edit().putString(KEY_VENUE_STATUS, status.name).apply()
        Timber.d("Venue status saved: ${status.name}")
    }

    /**
     * Get venue status
     * @return VenueStatus enum (defaults to ACTIVE if not set)
     */
    fun getVenueStatus(): VenueStatus {
        val statusStr = encryptedPrefs.getString(KEY_VENUE_STATUS, null)
        return VenueStatus.fromString(statusStr)
    }

    /**
     * Check if venue is operational (can process payments)
     * @return true if venue status allows operations
     */
    fun isVenueOperational(): Boolean {
        return VenueStatus.isOperational(getVenueStatus())
    }

    /**
     * Check if venue is in demo/trial mode
     * @return true if venue is LIVE_DEMO or TRIAL
     */
    fun isVenueDemo(): Boolean {
        return VenueStatus.isDemo(getVenueStatus())
    }

    // ========== Loyalty Program (Toast/Square Pattern) ==========

    /**
     * Save loyalty program active status
     *
     * Toast/Square pattern: If inactive, hide loyalty-related UI elements
     * @param active true if venue has loyalty program enabled
     */
    fun saveLoyaltyActive(active: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_LOYALTY_ACTIVE, active).apply()
        Timber.d("🎁 Loyalty active status saved: $active")
    }

    /**
     * Get loyalty program active status
     *
     * Used to conditionally show/hide loyalty points in customer UI
     * @return true if loyalty program is active (default false)
     */
    fun isLoyaltyActive(): Boolean {
        return encryptedPrefs.getBoolean(KEY_LOYALTY_ACTIVE, false)
    }

    // ========== Master Login (SUPERADMIN Emergency Access) ==========

    /**
     * Save master login flag
     *
     * 🔐 Master TOTP sessions bypass venue-specific rules:
     * - Clock-in/out requirements
     * - Checkout timeouts
     * - Session restrictions
     *
     * @param isMaster true if this is a master TOTP login
     */
    fun saveMasterLogin(isMaster: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_MASTER_LOGIN, isMaster).apply()
        Timber.d("🔐 Master login flag saved: $isMaster")
    }

    /**
     * Check if current session is a master login
     *
     * 🔐 Used to bypass venue rules for emergency support access:
     * - Skip clock-in requirement
     * - Skip checkout/session timeouts
     * - Provide unrestricted access for diagnostics
     *
     * @return true if this is a master TOTP session (default false)
     */
    fun isMasterLogin(): Boolean {
        return encryptedPrefs.getBoolean(KEY_MASTER_LOGIN, false)
    }

    // ========== Staff PIN (para volver a pedir su sesión en el reloj checador (`AuthRepository.comprobarMiPin`)) ==========

    /**
     * Save staff PIN for timeclock access from WelcomeScreen
     *
     * Stored after successful login so WelcomeScreen can navigate to
     * TimeclockScreen without re-entering PIN.
     * Cleared on logout (part of clearSession).
     *
     * @param pin Staff PIN
     */
    fun saveStaffPin(pin: String) {
        encryptedPrefs.edit().putString(KEY_STAFF_PIN, pin).apply()
    }

    /**
     * Get stored staff PIN
     * @return Staff PIN or null if not stored
     */
    fun getStaffPin(): String? {
        return encryptedPrefs.getString(KEY_STAFF_PIN, null)
    }

    /**
     * Check if venue supports table service
     *
     * Table service is available for:
     * - RESTAURANT
     * - BAR
     * - CAFE
     * - FAST_FOOD
     *
     * NOT available for:
     * - FOOD_TRUCK
     * - RETAIL_STORE
     * - HOTEL_RESTAURANT (uses room service instead)
     * - FITNESS_STUDIO
     * - SPA
     * - OTHER
     *
     * @return true if venue supports table service
     */
    fun supportsTableService(): Boolean {
        val type = getVenueType() ?: return true  // Default to true if not set
        return type in listOf("RESTAURANT", "BAR", "CAFE", "FAST_FOOD")
    }

    /**
     * Save staff permissions (comma-separated)
     * @param permissions List of permission strings
     */
    fun savePermissions(permissions: List<String>) {
        val permissionsStr = permissions.joinToString(",")
        encryptedPrefs.edit().putString(KEY_PERMISSIONS, permissionsStr).apply()
    }

    /**
     * Get staff permissions
     * @return List of permission strings
     */
    fun getPermissions(): List<String> {
        val permissionsStr = encryptedPrefs.getString(KEY_PERMISSIONS, null)
        return permissionsStr?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
    }

    /**
     * Check if staff has specific permission
     * @param permission Permission to check
     * @return true if permission exists
     */
    fun hasPermission(permission: String): Boolean {
        return getPermissions().contains(permission)
    }

    // ========== Blumon Credentials ==========

    /**
     * Save Blumon merchant ID
     * @param merchantId Blumon merchant identifier
     */
    fun saveBlumonMerchantId(merchantId: String) {
        encryptedPrefs.edit().putString(KEY_BLUMON_MERCHANT_ID, merchantId).apply()
        Timber.d("Blumon merchant ID saved")
    }

    /**
     * Get Blumon merchant ID
     * @return Merchant ID or null if not configured
     */
    fun getBlumonMerchantId(): String? {
        return encryptedPrefs.getString(KEY_BLUMON_MERCHANT_ID, null)
    }

    /**
     * Save Blumon terminal ID
     * @param terminalId Blumon terminal identifier
     */
    fun saveBlumonTerminalId(terminalId: String) {
        encryptedPrefs.edit().putString(KEY_BLUMON_TERMINAL_ID, terminalId).apply()
        Timber.d("Blumon terminal ID saved")
    }

    /**
     * Get Blumon terminal ID
     * @return Terminal ID or null if not configured
     */
    fun getBlumonTerminalId(): String? {
        return encryptedPrefs.getString(KEY_BLUMON_TERMINAL_ID, null)
    }

    /**
     * Save Blumon API credentials
     * @param username Blumon API username
     * @param password Blumon API password
     */
    fun saveBlumonCredentials(username: String, password: String) {
        encryptedPrefs.edit().apply {
            putString(KEY_BLUMON_USERNAME, username)
            putString(KEY_BLUMON_PASSWORD, password)
        }.apply()
        Timber.d("Blumon credentials saved securely")
    }

    /**
     * Get Blumon API username
     * @return Username or null if not configured
     */
    fun getBlumonUsername(): String? {
        return encryptedPrefs.getString(KEY_BLUMON_USERNAME, null)
    }

    /**
     * Get Blumon API password
     * @return Password or null if not configured
     */
    fun getBlumonPassword(): String? {
        return encryptedPrefs.getString(KEY_BLUMON_PASSWORD, null)
    }

    /**
     * Check if Blumon credentials are configured
     * @return true if both username and password exist
     */
    fun hasBlumonCredentials(): Boolean {
        return getBlumonUsername() != null && getBlumonPassword() != null
    }

    /**
     * Clear all Blumon credentials
     */
    fun clearBlumonCredentials() {
        encryptedPrefs.edit().apply {
            remove(KEY_BLUMON_MERCHANT_ID)
            remove(KEY_BLUMON_TERMINAL_ID)
            remove(KEY_BLUMON_USERNAME)
            remove(KEY_BLUMON_PASSWORD)
        }.apply()
        Timber.d("Blumon credentials cleared")
    }

    // ========== Settings ==========

    /**
     * Save last sync timestamp
     * @param timestamp Unix timestamp in milliseconds
     */
    fun saveLastSyncTimestamp(timestamp: Long) {
        encryptedPrefs.edit().putLong(KEY_LAST_SYNC_TIMESTAMP, timestamp).apply()
    }

    /**
     * Get last sync timestamp
     * @return Unix timestamp or 0 if never synced
     */
    fun getLastSyncTimestamp(): Long {
        return encryptedPrefs.getLong(KEY_LAST_SYNC_TIMESTAMP, 0L)
    }

    /**
     * Save offline mode setting
     * @param isOffline true if app is in offline mode
     */
    fun saveOfflineMode(isOffline: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_IS_OFFLINE_MODE, isOffline).apply()
    }

    /**
     * Get offline mode setting
     * @return true if app is in offline mode
     */
    fun isOfflineMode(): Boolean {
        return encryptedPrefs.getBoolean(KEY_IS_OFFLINE_MODE, false)
    }

    /**
     * Save selected language
     * @param languageCode ISO 639-1 language code (e.g., "es", "en")
     */
    fun saveLanguage(languageCode: String) {
        encryptedPrefs.edit().putString(KEY_SELECTED_LANGUAGE, languageCode).apply()
    }

    /**
     * Get selected language
     * @return Language code or "es" (default)
     */
    fun getLanguage(): String {
        return encryptedPrefs.getString(KEY_SELECTED_LANGUAGE, "es") ?: "es"
    }

    /**
     * Save dark mode preference
     *
     * Device-level preference, NOT session-scoped.
     * Persists across logout/login (not cleared in clearSession).
     *
     * @param isDark true for dark mode, false for light mode
     */
    fun saveIsDarkMode(isDark: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_IS_DARK_MODE, isDark).apply()
    }

    /**
     * Get dark mode preference
     * @return true if dark mode, false for light mode (default: Dark)
     */
    fun getIsDarkMode(): Boolean {
        return encryptedPrefs.getBoolean(KEY_IS_DARK_MODE, true)
    }

    /**
     * «Pedir sin caja prendida»: este negocio ya vio el recuadro «Pedidos por pagar» (con tienda, guardados o pagados en línea). Lo
     * escribe el vigía en cada lectura buena; si la app arranca sin red, el recuadro sale con «Sin conexión» sólo donde ya existía.
     * Por negocio y fuera de la sesión: cambiar de usuario no lo borra.
     */
    fun setRecuadroPorPagarVisto(venueId: String, visto: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_RECUADRO_POR_PAGAR_VISTO + venueId, visto).apply()
    }

    fun getRecuadroPorPagarVisto(venueId: String): Boolean = encryptedPrefs.getBoolean(KEY_RECUADRO_POR_PAGAR_VISTO + venueId, false)

    /**
     * Save product catalog display mode (Menu tab).
     *
     * Device-level preference, not tied to session.
     * Persists across logout/login for consistent operator workflow.
     */
    fun saveOrderingProductDisplayMode(mode: ProductDisplayMode) {
        encryptedPrefs.edit()
            .putString(KEY_ORDERING_PRODUCT_DISPLAY_MODE, mode.preferenceValue)
            .apply()
    }

    /**
     * Get product catalog display mode preference.
     * Defaults to 3-column grid for fastest scanning/tap density.
     */
    fun getOrderingProductDisplayMode(): ProductDisplayMode {
        val stored = encryptedPrefs.getString(KEY_ORDERING_PRODUCT_DISPLAY_MODE, null)
        return ProductDisplayMode.fromPreference(stored)
    }

    // ========== Terminal Activation ==========

    /**
     * Save terminal serial number (set during activation)
     * @param serialNumber Device serial number
     */
    fun saveSerialNumber(serialNumber: String) {
        encryptedPrefs.edit().putString(KEY_SERIAL_NUMBER, serialNumber).apply()
        Timber.d("Serial number saved securely")
    }

    /**
     * Get terminal serial number
     * @return Serial number or null if not activated
     */
    fun getSerialNumber(): String? {
        return encryptedPrefs.getString(KEY_SERIAL_NUMBER, null)
    }

    /**
     * Check if terminal is activated (has serial number)
     * @return true if serial number exists
     */
    fun isTerminalActivated(): Boolean {
        return getSerialNumber() != null
    }

    /**
     * Save terminal ID (server-assigned CUID)
     * Set during activation (code or remote)
     * @param terminalId Server-assigned terminal ID
     */
    fun saveTerminalId(terminalId: String) {
        encryptedPrefs.edit().putString(KEY_TERMINAL_ID, terminalId).commit() // lo último de activarla: con él baja a disco lo anterior (la serie)
        Timber.d("Terminal ID saved securely")
    }

    /**
     * Get terminal ID
     * @return Terminal ID or null if not activated
     */
    fun getTerminalId(): String? {
        return encryptedPrefs.getString(KEY_TERMINAL_ID, null)
    }

    /**
     * Save venue timezone
     * Used for displaying dates/times in venue's local timezone
     * @param timezone IANA timezone string (e.g., "America/Mexico_City")
     */
    fun saveVenueTimezone(timezone: String) {
        encryptedPrefs.edit().putString(KEY_VENUE_TIMEZONE, timezone).apply()
        Timber.d("Venue timezone saved: $timezone")
    }

    /**
     * Get venue timezone
     * @return IANA timezone string or null if not set
     */
    fun getVenueTimezone(): String? {
        return encryptedPrefs.getString(KEY_VENUE_TIMEZONE, null)
    }

    // ========== Utility Methods ==========

    /**
     * Clear ALL data from secure storage
     * ⚠️ USE WITH CAUTION - This will delete everything
     */
    fun clearAll() = vaciar(encryptedPrefs)

    private fun vaciar(prefs: SharedPreferences, venueId: String? = null) {
        // Un dato dañado no se conserva, pero tampoco impide borrar lo demás (hz:ece191fe:D2).
        val quedan = SOBREVIVEN_AL_BORRADO.associateWith { runCatching { prefs.getString(it, null) }.getOrNull() }
        fun SharedPreferences.Editor.conLoQueQueda() = apply { quedan.forEach { (llave, valor) -> putString(llave, valor) } }
        val listo = runCatching { prefs.edit().clear().conLoQueQueda().putString(KEY_VENUE_ID, venueId).commit() }.getOrElse {
            // `clear` del almacén cifrado lee todo antes de borrarlo. Lo que se queda se vuelve a escribir (cada escritura cambia su cifrado, y así se
            // reconoce por debajo), lo demás se borra sin leerlo y al final va la sucursal: en ningún momento falta lo que se conserva.
            Timber.e(it, "❌ [SecureStorage] Hay un dato que no se deja leer: se borra sin descifrar")
            val antes = sinDescifrar.all
            fun esDeAntes(llave: String, valor: Any?) = valor == antes[llave] && !llave.startsWith("__androidx_security_crypto") // con ésas descifra
            prefs.edit().conLoQueQueda().commit() &&
                sinDescifrar.edit().apply { sinDescifrar.all.forEach { (llave, valor) -> if (esDeAntes(llave, valor)) remove(llave) } }.commit() &&
                prefs.edit().putString(KEY_VENUE_ID, venueId).commit()
        }
        check(listo) { "Could not clear terminal data" }
        Timber.w("All secure storage data cleared")
    }

    /**
     * Generic method to save string value
     * @param key Storage key
     * @param value String value to save
     */
    /** Complete access snapshots must reach disk before the UI observes them. */
    fun putStringDurably(key: String, value: String) {
        check(encryptedPrefs.edit().putString(key, value).commit()) { "Could not persist the access snapshot" }
    }

    fun putString(key: String, value: String) {
        encryptedPrefs.edit().putString(key, value).apply()
    }

    /**
     * Generic method to get string value
     * @param key Storage key
     * @param defaultValue Default value if key doesn't exist
     * @return Stored value or default
     */
    fun getString(key: String, defaultValue: String? = null): String? {
        return encryptedPrefs.getString(key, defaultValue)
    }

    /**
     * Generic method to save boolean value
     * @param key Storage key
     * @param value Boolean value to save
     */
    fun putBoolean(key: String, value: Boolean) {
        encryptedPrefs.edit().putBoolean(key, value).apply()
    }

    /**
     * Generic method to get boolean value
     * @param key Storage key
     * @param defaultValue Default value if key doesn't exist
     * @return Stored value or default
     */
    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        return encryptedPrefs.getBoolean(key, defaultValue)
    }

    /**
     * Generic method to save long value
     * @param key Storage key
     * @param value Long value to save
     */
    fun putLong(key: String, value: Long) {
        encryptedPrefs.edit().putLong(key, value).apply()
    }

    /**
     * Generic method to get long value
     * @param key Storage key
     * @param defaultValue Default value if key doesn't exist
     * @return Stored value or default
     */
    fun getLong(key: String, defaultValue: Long = 0L): Long {
        return encryptedPrefs.getLong(key, defaultValue)
    }

    /**
     * Check if key exists in storage
     * @param key Storage key
     * @return true if key exists
     */
    fun contains(key: String): Boolean {
        return encryptedPrefs.contains(key)
    }

    /**
     * Remove specific key from storage
     * @param key Storage key to remove
     */
    fun remove(key: String) {
        encryptedPrefs.edit().remove(key).apply()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // BLUMON SDK INITIALIZATION TIMESTAMP
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Save last Blumon SDK initialization timestamp
     *
     * Used by InitializationManager to enforce "init only once every 24 hours" policy
     * per Edgardo's recommendation (2025-11-05)
     *
     * @param timestamp Unix epoch milliseconds (System.currentTimeMillis())
     */
    fun saveLastBlumonInitTimestamp(timestamp: Long) {
        encryptedPrefs.edit().putLong(KEY_BLUMON_LAST_INIT_TIMESTAMP, timestamp).apply()
        Timber.d("💾 Blumon last init timestamp saved: $timestamp")
    }

    /**
     * Get last Blumon SDK initialization timestamp
     *
     * Returns null if SDK has never been initialized (first run)
     *
     * @return Unix epoch milliseconds or null if never initialized
     */
    fun getLastBlumonInitTimestamp(): Long? {
        return if (encryptedPrefs.contains(KEY_BLUMON_LAST_INIT_TIMESTAMP)) {
            encryptedPrefs.getLong(KEY_BLUMON_LAST_INIT_TIMESTAMP, 0L)
        } else {
            null
        }
    }

    fun saveLastBlumonInitPosId(posId: String) {
        encryptedPrefs.edit().putString(KEY_BLUMON_LAST_INIT_POS_ID, posId).apply()
        Timber.d("💾 Blumon last init posId saved: $posId")
    }

    fun getLastBlumonInitPosId(): String? {
        return encryptedPrefs.getString(KEY_BLUMON_LAST_INIT_POS_ID, null)
    }

    fun saveLastBlumonInitContext(posId: String, serial: String, environment: String, cacheVersion: Int) {
        encryptedPrefs.edit()
            .putString(KEY_BLUMON_LAST_INIT_POS_ID, posId)
            .putString(KEY_BLUMON_LAST_INIT_SERIAL, serial)
            .putString(KEY_BLUMON_LAST_INIT_ENVIRONMENT, environment)
            .putInt(KEY_BLUMON_LAST_INIT_CACHE_VERSION, cacheVersion)
            .apply()
        Timber.d("💾 Blumon init context saved: posId=$posId serial=$serial env=$environment version=$cacheVersion")
    }

    fun getLastBlumonInitSerial(): String? {
        return encryptedPrefs.getString(KEY_BLUMON_LAST_INIT_SERIAL, null)
    }

    fun getLastBlumonInitEnvironment(): String? {
        return encryptedPrefs.getString(KEY_BLUMON_LAST_INIT_ENVIRONMENT, null)
    }

    fun getLastBlumonInitCacheVersion(): Int {
        return encryptedPrefs.getInt(KEY_BLUMON_LAST_INIT_CACHE_VERSION, 0)
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TPV SETTINGS (Configurable Payment Flow Screens)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Save TPV screen configuration settings
     *
     * Caches venue-specific payment flow settings for offline access.
     * Settings control which screens are shown during the payment process.
     *
     * @param settings TpvSettings domain model
     */
    fun saveTpvSettings(settings: TpvSettings) {
        encryptedPrefs.edit().apply {
            putBoolean(KEY_TPV_SHOW_REVIEW, settings.showReviewScreen)
            putBoolean(KEY_TPV_SHOW_TIP, settings.showTipScreen)
            putBoolean(KEY_TPV_SHOW_RECEIPT, settings.showReceiptScreen)
            if (settings.defaultTipPercentage != null) {
                putInt(KEY_TPV_DEFAULT_TIP, settings.defaultTipPercentage)
            } else {
                remove(KEY_TPV_DEFAULT_TIP)
            }
            putString(KEY_TPV_TIP_SUGGESTIONS, settings.tipSuggestions.joinToString(","))
            putBoolean(KEY_TPV_REQUIRE_PIN, settings.requirePinLogin)
            // Step 4: Sale Verification settings
            putBoolean(KEY_TPV_SHOW_VERIFICATION, settings.showVerificationScreen)
            putBoolean(KEY_TPV_REQUIRE_VERIFICATION_PHOTO, settings.requireVerificationPhoto)
            putBoolean(KEY_TPV_REQUIRE_VERIFICATION_BARCODE, settings.requireVerificationBarcode)
            // Shift system toggle
            putBoolean(KEY_ENABLE_SHIFTS, settings.enableShifts)
            // Card payment server-decoupling kill-switch
            putBoolean(KEY_REQUIRE_SERVER_FOR_CARD, settings.requireAvoqadoServerForCardPayment)
            // Attendance verification (clock-in/out with selfie + GPS)
            putBoolean(KEY_TPV_REQUIRE_CLOCK_IN_PHOTO, settings.requireClockInPhoto)
            putBoolean(KEY_TPV_REQUIRE_CLOCK_OUT_PHOTO, settings.requireClockOutPhoto)
            // Session security: require active clock-in to access system
            putBoolean(KEY_TPV_REQUIRE_CLOCK_IN_TO_LOGIN, settings.requireClockInToLogin)
            // Kiosk mode settings
            putBoolean(KEY_TPV_KIOSK_MODE_ENABLED, settings.kioskModeEnabled)
            if (settings.kioskDefaultMerchantId != null) {
                putString(KEY_TPV_KIOSK_DEFAULT_MERCHANT_ID, settings.kioskDefaultMerchantId)
            } else {
                remove(KEY_TPV_KIOSK_DEFAULT_MERCHANT_ID)
            }
            // Home screen button visibility
            putBoolean(KEY_TPV_SHOW_QUICK_PAYMENT, settings.showQuickPayment)
            putBoolean(KEY_TPV_SHOW_ORDER_MANAGEMENT, settings.showOrderManagement)
            putBoolean(KEY_TPV_SHOW_REPORTS, settings.showReports)
            putBoolean(KEY_TPV_SHOW_PAYMENTS, settings.showPayments)
            putBoolean(KEY_TPV_SHOW_SUPPORT, settings.showSupport)
            putBoolean(KEY_TPV_SHOW_GOALS, settings.showGoals)
            // Crypto payment option
            putBoolean(KEY_TPV_SHOW_CRYPTO_OPTION, settings.showCryptoOption)
            // AngelPay SDK rollout
            putBoolean(KEY_TPV_ANGELPAY_SDK_ENABLED, settings.angelPaySdkEnabled)
            putBoolean(KEY_TPV_ANGELPAY_SDK_FALLBACK_ENABLED, settings.angelPaySdkFallbackEnabled)
            // Phase 0: Cellular failover rollout controls
            putString(KEY_TPV_CELLULAR_FAILOVER_MODE, settings.cellularFailoverMode.name)
            putInt(KEY_TPV_CELLULAR_FAILOVER_BAD_READINGS_THRESHOLD, settings.cellularFailoverBadReadingsThreshold)
            putInt(KEY_TPV_CELLULAR_FAILOVER_COOLDOWN_SECONDS, settings.cellularFailoverCooldownSeconds)
            putInt(KEY_TPV_CELLULAR_FAILOVER_MIN_CELL_HOLD_SECONDS, settings.cellularFailoverMinCellHoldSeconds)
            // La libreta (write-ahead payment ledger) rollout flag
            putString(KEY_TPV_PAYMENT_LEDGER_MODE, settings.paymentLedgerMode.name)
            // Restaurant mode (Mesas module entry point)
            putBoolean(KEY_TPV_RESTAURANT_MODE, settings.restaurantModeEnabled)
            // Server-owned effective cash-reconciliation capability
            putBoolean(KEY_TPV_CASH_RECONCILIATION, settings.cashReconciliationEnabled)
        }.apply()
        Timber.d("💾 TPV settings saved: showReview=${settings.showReviewScreen}, showTip=${settings.showTipScreen}, showReceipt=${settings.showReceiptScreen}, showVerification=${settings.showVerificationScreen}, enableShifts=${settings.enableShifts}, kioskEnabled=${settings.kioskModeEnabled}, showQuickPayment=${settings.showQuickPayment}, showOrderManagement=${settings.showOrderManagement}, showCrypto=${settings.showCryptoOption}, failoverMode=${settings.cellularFailoverMode}, ledgerMode=${settings.paymentLedgerMode}")
    }

    /**
     * Get TPV screen configuration settings
     *
     * Returns cached settings or defaults if not configured.
     * Defaults enable all screens for maximum compatibility.
     *
     * @return TpvSettings domain model
     */
    fun getTpvSettings(): TpvSettings {
        val tipSuggestionsStr = encryptedPrefs.getString(KEY_TPV_TIP_SUGGESTIONS, null)
        val tipSuggestions = tipSuggestionsStr
            ?.split(",")
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(10, 15, 20)

        val defaultTip = if (encryptedPrefs.contains(KEY_TPV_DEFAULT_TIP)) {
            encryptedPrefs.getInt(KEY_TPV_DEFAULT_TIP, 15)
        } else {
            null
        }

        return TpvSettings(
            showReviewScreen = encryptedPrefs.getBoolean(KEY_TPV_SHOW_REVIEW, true),
            showTipScreen = encryptedPrefs.getBoolean(KEY_TPV_SHOW_TIP, true),
            showReceiptScreen = encryptedPrefs.getBoolean(KEY_TPV_SHOW_RECEIPT, true),
            defaultTipPercentage = defaultTip,
            tipSuggestions = tipSuggestions,
            requirePinLogin = encryptedPrefs.getBoolean(KEY_TPV_REQUIRE_PIN, true),
            // Step 4: Sale Verification settings (default: disabled)
            showVerificationScreen = encryptedPrefs.getBoolean(KEY_TPV_SHOW_VERIFICATION, false),
            requireVerificationPhoto = encryptedPrefs.getBoolean(KEY_TPV_REQUIRE_VERIFICATION_PHOTO, false),
            requireVerificationBarcode = encryptedPrefs.getBoolean(KEY_TPV_REQUIRE_VERIFICATION_BARCODE, false),
            // Shift system toggle (default: enabled)
            enableShifts = encryptedPrefs.getBoolean(KEY_ENABLE_SHIFTS, true),
            // Card payment server-decoupling kill-switch (default: true = legacy behavior)
            requireAvoqadoServerForCardPayment = encryptedPrefs.getBoolean(KEY_REQUIRE_SERVER_FOR_CARD, true),
            // Attendance verification (default: disabled)
            requireClockInPhoto = encryptedPrefs.getBoolean(KEY_TPV_REQUIRE_CLOCK_IN_PHOTO, false),
            requireClockOutPhoto = encryptedPrefs.getBoolean(KEY_TPV_REQUIRE_CLOCK_OUT_PHOTO, false),
            // Session security (default: disabled)
            requireClockInToLogin = encryptedPrefs.getBoolean(KEY_TPV_REQUIRE_CLOCK_IN_TO_LOGIN, false),
            // Kiosk mode settings
            kioskModeEnabled = encryptedPrefs.getBoolean(KEY_TPV_KIOSK_MODE_ENABLED, false),
            kioskDefaultMerchantId = encryptedPrefs.getString(KEY_TPV_KIOSK_DEFAULT_MERCHANT_ID, null),
            // Home screen button visibility (default: enabled)
            showQuickPayment = encryptedPrefs.getBoolean(KEY_TPV_SHOW_QUICK_PAYMENT, true),
            showOrderManagement = encryptedPrefs.getBoolean(KEY_TPV_SHOW_ORDER_MANAGEMENT, false), // LEGACY sin efecto (D34)
            showReports = encryptedPrefs.getBoolean(KEY_TPV_SHOW_REPORTS, true),
            showPayments = encryptedPrefs.getBoolean(KEY_TPV_SHOW_PAYMENTS, true),
            showSupport = encryptedPrefs.getBoolean(KEY_TPV_SHOW_SUPPORT, true),
            showGoals = encryptedPrefs.getBoolean(KEY_TPV_SHOW_GOALS, true),
            // Crypto payment option (default: disabled)
            showCryptoOption = encryptedPrefs.getBoolean(KEY_TPV_SHOW_CRYPTO_OPTION, false),
            // AngelPay SDK rollout flags (default: enabled)
            angelPaySdkEnabled = encryptedPrefs.getBoolean(KEY_TPV_ANGELPAY_SDK_ENABLED, true),
            angelPaySdkFallbackEnabled = encryptedPrefs.getBoolean(KEY_TPV_ANGELPAY_SDK_FALLBACK_ENABLED, true),
            // Phase 0: Cellular failover rollout controls (default: OFF)
            cellularFailoverMode = CellularFailoverMode.fromRaw(
                encryptedPrefs.getString(KEY_TPV_CELLULAR_FAILOVER_MODE, null)
            ),
            cellularFailoverBadReadingsThreshold = encryptedPrefs.getInt(
                KEY_TPV_CELLULAR_FAILOVER_BAD_READINGS_THRESHOLD,
                3
            ),
            cellularFailoverCooldownSeconds = encryptedPrefs.getInt(
                KEY_TPV_CELLULAR_FAILOVER_COOLDOWN_SECONDS,
                60
            ),
            cellularFailoverMinCellHoldSeconds = encryptedPrefs.getInt(
                KEY_TPV_CELLULAR_FAILOVER_MIN_CELL_HOLD_SECONDS,
                120
            ),
            // La libreta (write-ahead payment ledger) rollout flag (default: OFF)
            paymentLedgerMode = PaymentLedgerMode.fromRaw(
                encryptedPrefs.getString(KEY_TPV_PAYMENT_LEDGER_MODE, null)
            ),
            // Restaurant mode (Mesas module entry point) — default: disabled
            restaurantModeEnabled = encryptedPrefs.getBoolean(KEY_TPV_RESTAURANT_MODE, false),
            // Server-owned capability — old installs / missing cache stay disabled
            cashReconciliationEnabled = isCashReconciliationEnabled(),
        )
    }

    /**
     * Whether the backend-resolved cash-reconciliation capability is enabled.
     * Missing cache keys (old APK/server, first launch, cleared venue) fail
     * closed for this additive feature without affecting shift closing.
     */
    fun isCashReconciliationEnabled(): Boolean =
        encryptedPrefs.getBoolean(KEY_TPV_CASH_RECONCILIATION, false)

    /**
     * True while a local-first `restaurantModeEnabled` write (toggled on the
     * terminal, possibly offline) has NOT yet been confirmed synced to the
     * backend. [TpvSettingsRepository.refreshFromTerminalConfig] MUST check
     * this before letting a GET response's `restaurantModeEnabled` overwrite
     * the local value — otherwise a terminal-config fetch that races an
     * unsynced local toggle (e.g. app restarted before reconnecting) silently
     * reverts the operator's choice. Real bug found verifying on hardware
     * 2026-07-28: toggle ON while offline → force-stop → relaunch (now
     * online) → the startup GET still returned the server's stale `false`
     * → "Mesas" tile disappeared again even though the operator never
     * touched the switch.
     */
    fun getRestaurantModePendingSync(): Boolean =
        encryptedPrefs.getBoolean(KEY_TPV_RESTAURANT_MODE_PENDING_SYNC, false)

    fun setRestaurantModePendingSync(pending: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_TPV_RESTAURANT_MODE_PENDING_SYNC, pending).apply()
    }

    /**
     * Clear TPV settings (useful when switching venues)
     */
    fun clearTpvSettings() {
        encryptedPrefs.edit().apply {
            remove(KEY_TPV_SHOW_REVIEW)
            remove(KEY_TPV_SHOW_TIP)
            remove(KEY_TPV_SHOW_RECEIPT)
            remove(KEY_TPV_DEFAULT_TIP)
            remove(KEY_TPV_TIP_SUGGESTIONS)
            remove(KEY_TPV_REQUIRE_PIN)
            // Step 4: Sale Verification settings
            remove(KEY_TPV_SHOW_VERIFICATION)
            remove(KEY_TPV_REQUIRE_VERIFICATION_PHOTO)
            remove(KEY_TPV_REQUIRE_VERIFICATION_BARCODE)
            // Shift system toggle
            remove(KEY_ENABLE_SHIFTS)
            // Card payment server-decoupling kill-switch
            remove(KEY_REQUIRE_SERVER_FOR_CARD)
            // Attendance verification
            remove(KEY_TPV_REQUIRE_CLOCK_IN_PHOTO)
            remove(KEY_TPV_REQUIRE_CLOCK_OUT_PHOTO)
            // Session security
            remove(KEY_TPV_REQUIRE_CLOCK_IN_TO_LOGIN)
            // Kiosk mode settings
            remove(KEY_TPV_KIOSK_MODE_ENABLED)
            remove(KEY_TPV_KIOSK_DEFAULT_MERCHANT_ID)
            // Home screen button visibility
            remove(KEY_TPV_SHOW_QUICK_PAYMENT)
            remove(KEY_TPV_SHOW_ORDER_MANAGEMENT)
            remove(KEY_TPV_SHOW_REPORTS)
            remove(KEY_TPV_SHOW_PAYMENTS)
            remove(KEY_TPV_SHOW_SUPPORT)
            remove(KEY_TPV_SHOW_GOALS)
            // Crypto payment option
            remove(KEY_TPV_SHOW_CRYPTO_OPTION)
            // AngelPay SDK rollout flags
            remove(KEY_TPV_ANGELPAY_SDK_ENABLED)
            remove(KEY_TPV_ANGELPAY_SDK_FALLBACK_ENABLED)
            // Phase 0: Cellular failover rollout controls
            remove(KEY_TPV_CELLULAR_FAILOVER_MODE)
            remove(KEY_TPV_CELLULAR_FAILOVER_BAD_READINGS_THRESHOLD)
            remove(KEY_TPV_CELLULAR_FAILOVER_COOLDOWN_SECONDS)
            remove(KEY_TPV_CELLULAR_FAILOVER_MIN_CELL_HOLD_SECONDS)
            // La libreta (write-ahead payment ledger) rollout flag
            remove(KEY_TPV_PAYMENT_LEDGER_MODE)
            // Restaurant mode (Mesas module entry point)
            remove(KEY_TPV_RESTAURANT_MODE)
            // Server-owned cash-reconciliation capability
            remove(KEY_TPV_CASH_RECONCILIATION)
            remove(KEY_TPV_RESTAURANT_MODE_PENDING_SYNC)
        }.apply()
        Timber.d("TPV settings cleared")
    }

    /**
     * Check if Shift System is enabled for this terminal.
     * Default: true (Shift system active)
     */
    fun isShiftSystemEnabled(): Boolean {
        return try {
            encryptedPrefs.getBoolean(KEY_ENABLE_SHIFTS, true)
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to read enable_shifts preference, defaulting to true")
            true
        }
    }

    /**
     * Enable or disable Shift System.
     * @param enabled true to enable shifts, false to disable
     */
    fun setShiftSystemEnabled(enabled: Boolean) {
        try {
            encryptedPrefs.edit().putBoolean(KEY_ENABLE_SHIFTS, enabled).apply()
            Timber.i("💾 Shift system ${if (enabled) "ENABLED" else "DISABLED"}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to save enable_shifts preference")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TERMINAL LOCK STATE (Persisted across app restarts)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Save lock state to persist across app restarts
     *
     * When terminal is locked remotely from dashboard, state must survive:
     * - App restart
     * - Device reboot
     * - App reinstall (until factory reset or storage clear)
     *
     * @param isLocked Whether terminal is locked
     * @param reason Optional reason for lock
     * @param message Optional custom message
     * @param lockedBy Who locked the terminal
     */
    fun saveLockState(isLocked: Boolean, reason: String?, message: String?, lockedBy: String?) {
        encryptedPrefs.edit().apply {
            putBoolean(KEY_IS_LOCKED, isLocked)
            if (isLocked) {
                reason?.let { putString(KEY_LOCK_REASON, it) }
                message?.let { putString(KEY_LOCK_MESSAGE, it) }
                lockedBy?.let { putString(KEY_LOCKED_BY, it) }
            } else {
                remove(KEY_LOCK_REASON)
                remove(KEY_LOCK_MESSAGE)
                remove(KEY_LOCKED_BY)
            }
        }.apply()
        Timber.d("🔒 Lock state persisted: isLocked=$isLocked, by=$lockedBy")
    }

    // hz:77a30fe8:D2: la sucursal que el último latido dijo que NO opera. Se guarda con su id y sobrevive a reiniciar sin internet; en otra
    // sucursal ya no cuenta ([sucursalSuspendida]). Un flujo, para que una pantalla de cobro abierta se entere.
    private val sucursalSuspendidaGuardada by lazy { MutableStateFlow(encryptedPrefs.getString(KEY_SUCURSAL_SUSPENDIDA, null)) }
    val sucursalSuspendidaId: StateFlow<String?> get() = sucursalSuspendidaGuardada

    /** [venueId]: la que no opera; `null` = ya opera. Sin cambio no escribe (el latido llega cada 30 s). */
    fun guardarSucursalSuspendida(venueId: String?) {
        if (sucursalSuspendidaGuardada.value == venueId) return
        encryptedPrefs.edit().putString(KEY_SUCURSAL_SUSPENDIDA, venueId).apply()
        sucursalSuspendidaGuardada.value = venueId
        Timber.w("🏪 [Sucursal] ${if (venueId == null) "Vuelve a operar: se prenden los cobros" else "Suspendida: se apagan los cobros"}")
    }

    /** ¿La sucursal de ESTA terminal está suspendida, hasta donde se sabe? */
    fun sucursalSuspendida(): Boolean = sucursalSuspendidaGuardada.value.let { it != null && it == getVenueId() }

    /**
     * Get persisted lock state
     * @return true if terminal is locked
     */
    fun getIsLocked(): Boolean {
        return encryptedPrefs.getBoolean(KEY_IS_LOCKED, false)
    }

    /**
     * Get lock reason
     * @return Reason for lock or null
     */
    fun getLockReason(): String? {
        return encryptedPrefs.getString(KEY_LOCK_REASON, null)
    }

    /**
     * Get lock message
     * @return Custom lock message or null
     */
    fun getLockMessage(): String? {
        return encryptedPrefs.getString(KEY_LOCK_MESSAGE, null)
    }

    /**
     * Get who locked the terminal
     * @return Name/ID of locker or null
     */
    fun getLockedBy(): String? {
        return encryptedPrefs.getString(KEY_LOCKED_BY, null)
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // MAINTENANCE MODE STATE (Persisted across app restarts)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Save maintenance mode state to persist across app restarts
     *
     * When terminal enters maintenance from dashboard, state must survive:
     * - App restart
     * - Device reboot
     * - App reinstall (until factory reset or storage clear)
     *
     * @param isInMaintenance Whether terminal is in maintenance mode
     * @param reason Optional reason for maintenance
     * @param initiatedBy Who initiated maintenance mode
     */
    fun saveMaintenanceState(isInMaintenance: Boolean, reason: String?, initiatedBy: String?) {
        encryptedPrefs.edit().apply {
            putBoolean(KEY_IS_IN_MAINTENANCE, isInMaintenance)
            if (isInMaintenance) {
                reason?.let { putString(KEY_MAINTENANCE_REASON, it) }
                initiatedBy?.let { putString(KEY_MAINTENANCE_INITIATED_BY, it) }
            } else {
                remove(KEY_MAINTENANCE_REASON)
                remove(KEY_MAINTENANCE_INITIATED_BY)
            }
        }.apply()
        Timber.d("🛠️ Maintenance state persisted: isInMaintenance=$isInMaintenance, by=$initiatedBy")
    }

    /**
     * Get persisted maintenance state
     * @return true if terminal is in maintenance mode
     */
    fun getIsInMaintenance(): Boolean {
        return encryptedPrefs.getBoolean(KEY_IS_IN_MAINTENANCE, false)
    }

    /**
     * Get maintenance reason
     * @return Reason for maintenance or null
     */
    fun getMaintenanceReason(): String? {
        return encryptedPrefs.getString(KEY_MAINTENANCE_REASON, null)
    }

    /**
     * Get who initiated maintenance
     * @return Name/ID of initiator or null
     */
    fun getMaintenanceInitiatedBy(): String? {
        return encryptedPrefs.getString(KEY_MAINTENANCE_INITIATED_BY, null)
    }

    // ==================== KIOSK MODE STATE ====================

    /**
     * Persist kiosk mode state
     *
     * Kiosk mode transforms the terminal into a customer-facing self-service kiosk.
     * State persists across:
     * - App restart
     * - Device reboot
     *
     * @param isEnabled Whether kiosk mode is enabled
     */
    fun saveKioskMode(isEnabled: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_IS_KIOSK_MODE, isEnabled).apply()
        Timber.d("🥝 Kiosk mode persisted: isEnabled=$isEnabled")
    }

    /**
     * Get persisted kiosk mode state
     * @return true if terminal is in kiosk mode
     */
    fun getIsKioskMode(): Boolean {
        return encryptedPrefs.getBoolean(KEY_IS_KIOSK_MODE, false)
    }

    /**
     * Persist kiosk venue ID
     *
     * The venue ID is stored separately from the main auth context
     * so kiosk can operate even after staff session ends.
     *
     * @param venueId The venue ID for kiosk operations
     */
    fun saveKioskVenueId(venueId: String) {
        encryptedPrefs.edit().putString(KEY_KIOSK_VENUE_ID, venueId).apply()
        Timber.d("🥝 Kiosk venue ID persisted")
    }

    /**
     * Get persisted kiosk venue ID
     * @return venue ID for kiosk operations or null if not set
     */
    fun getKioskVenueId(): String? {
        return encryptedPrefs.getString(KEY_KIOSK_VENUE_ID, null)
    }

    // ==================== KIOSK PAYMENT SETTINGS ====================

    /**
     * Save tips enabled setting for kiosk
     * @param enabled Whether tips are enabled
     */
    fun saveTipsEnabled(enabled: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_KIOSK_TIPS_ENABLED, enabled).apply()
        Timber.d("🥝 Kiosk tips enabled: $enabled")
    }

    /**
     * Check if tips are enabled for kiosk
     * @return true if tips are enabled (default true)
     */
    fun isTipsEnabled(): Boolean {
        return encryptedPrefs.getBoolean(KEY_KIOSK_TIPS_ENABLED, true)
    }

    /**
     * Save review enabled setting for kiosk
     * @param enabled Whether review prompts are enabled
     */
    fun saveReviewEnabled(enabled: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_KIOSK_REVIEW_ENABLED, enabled).apply()
        Timber.d("🥝 Kiosk review enabled: $enabled")
    }

    /**
     * Check if review prompts are enabled for kiosk
     * @return true if review is enabled (default true)
     */
    fun isReviewEnabled(): Boolean {
        return encryptedPrefs.getBoolean(KEY_KIOSK_REVIEW_ENABLED, true)
    }

    /**
     * Save verification enabled setting for kiosk
     * @param enabled Whether customer verification is enabled
     */
    fun saveVerificationEnabled(enabled: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_KIOSK_VERIFICATION_ENABLED, enabled).apply()
        Timber.d("🥝 Kiosk verification enabled: $enabled")
    }

    /**
     * Check if verification is enabled for kiosk
     * @return true if verification is enabled (default false)
     */
    fun isVerificationEnabled(): Boolean {
        return encryptedPrefs.getBoolean(KEY_KIOSK_VERIFICATION_ENABLED, false)
    }

    /**
     * Clear all terminal state (lock + maintenance + kiosk)
     * Called during factory reset or venue change
     */
    fun clearTerminalState() {
        encryptedPrefs.edit().apply {
            remove(KEY_IS_LOCKED)
            remove(KEY_LOCK_REASON)
            remove(KEY_LOCK_MESSAGE)
            remove(KEY_LOCKED_BY)
            remove(KEY_IS_IN_MAINTENANCE)
            remove(KEY_MAINTENANCE_REASON)
            remove(KEY_MAINTENANCE_INITIATED_BY)
            remove(KEY_IS_KIOSK_MODE)
            remove(KEY_KIOSK_VENUE_ID)
            remove(KEY_KIOSK_TIPS_ENABLED)
            remove(KEY_KIOSK_REVIEW_ENABLED)
            remove(KEY_KIOSK_VERIFICATION_ENABLED)
        }.apply()
        Timber.d("Terminal state cleared (lock + maintenance + kiosk)")
    }

    // ==================== MODULE CACHE ====================

    private val gson = Gson()

    /**
     * Save modules to local cache
     *
     * Caches venue modules for offline access and quick lookups.
     * Modules are serialized as JSON and stored encrypted.
     *
     * @param modules List of VenueModuleDto to cache
     */
    fun saveModules(modules: List<VenueModuleDto>) {
        try {
            val json = gson.toJson(modules)
            encryptedPrefs.edit().putString(KEY_CACHED_MODULES, json).apply()
            Timber.d("📦 Modules cached: ${modules.size} modules (${modules.map { it.code }})")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to cache modules")
        }
    }

    /**
     * Get cached modules
     *
     * Retrieves modules from local cache.
     * Returns empty list if no modules are cached or parsing fails.
     *
     * @return List of cached VenueModuleDto
     */
    fun getCachedModules(): List<VenueModuleDto> {
        return try {
            val json = encryptedPrefs.getString(KEY_CACHED_MODULES, null)
            if (json.isNullOrBlank()) {
                Timber.d("📦 No cached modules found")
                emptyList()
            } else {
                val type = object : TypeToken<List<VenueModuleDto>>() {}.type
                val modules = gson.fromJson<List<VenueModuleDto>>(json, type)
                Timber.d("📦 Retrieved ${modules.size} cached modules")
                modules
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to read cached modules")
            emptyList()
        }
    }

    /**
     * Get a specific cached module by code
     *
     * @param moduleCode Module code to find (e.g., "SERIALIZED_INVENTORY")
     * @return VenueModuleDto or null if not found
     */
    fun getCachedModule(moduleCode: String): VenueModuleDto? {
        return getCachedModules().find { it.code == moduleCode }
    }

    /**
     * Clear cached modules
     *
     * Called on logout to remove stale module data.
     */
    fun clearCachedModules() {
        encryptedPrefs.edit().remove(KEY_CACHED_MODULES).apply()
        Timber.d("📦 Cached modules cleared")
    }

    // ==================== ANGELPAY CREDENTIALS ====================

    fun saveAngelPayCredentials(
        email: String,
        password: String,
        affiliation: String,
        commerceToken: String,
    ) {
        encryptedPrefs.edit().apply {
            putString(KEY_ANGELPAY_EMAIL, email)
            putString(KEY_ANGELPAY_PASSWORD, password)
            putString(KEY_ANGELPAY_AFFILIATION, affiliation)
            putString(KEY_ANGELPAY_COMMERCE_TOKEN, commerceToken)
            apply()
        }
        Timber.d("🔶 [AngelPay] Credentials saved (email=$email, affiliation=$affiliation)")
    }

    fun getAngelPayCredentials(): com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayCredentials? {
        val email = encryptedPrefs.getString(KEY_ANGELPAY_EMAIL, null) ?: return null
        val password = encryptedPrefs.getString(KEY_ANGELPAY_PASSWORD, null) ?: return null
        val affiliation = encryptedPrefs.getString(KEY_ANGELPAY_AFFILIATION, null) ?: return null
        val commerceToken = encryptedPrefs.getString(KEY_ANGELPAY_COMMERCE_TOKEN, null) ?: return null

        return com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayCredentials(
            email = email,
            password = password,
            affiliation = affiliation,
            commerceToken = commerceToken,
        )
    }

    fun clearAngelPayCredentials() {
        encryptedPrefs.edit().apply {
            remove(KEY_ANGELPAY_EMAIL)
            remove(KEY_ANGELPAY_PASSWORD)
            remove(KEY_ANGELPAY_AFFILIATION)
            remove(KEY_ANGELPAY_COMMERCE_TOKEN)
            apply()
        }
        Timber.d("🔶 [AngelPay] Credentials cleared")
    }
}
