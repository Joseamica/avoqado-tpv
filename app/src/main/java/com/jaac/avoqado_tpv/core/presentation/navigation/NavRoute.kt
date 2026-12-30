package com.jaac.avoqado_tpv.core.presentation.navigation

import android.net.Uri
import androidx.navigation.NavType
import androidx.navigation.navArgument

/**
 * Navigation routes for Avoqado TPV
 *
 * Sealed class defining all navigation destinations in the app.
 * Similar to Square POS navigation structure.
 */
sealed class NavRoute(val route: String) {
    /**
     * Splash screen - Initial loading and activation validation
     */
    data object Splash : NavRoute("splash")

    /**
     * Activation screen - Terminal activation with 6-char code
     * Required when device is not yet activated
     */
    data object Activation : NavRoute("activation")

    /**
     * Login screen - PIN authentication for staff
     * Shown after successful activation
     */
    data object Login : NavRoute("login")

    /**
     * Timeclock screen - Employee clock in/out and breaks
     * Accessed from Login screen with PIN (without creating full session)
     *
     * @param venueId Venue identifier
     * @param pin Staff PIN for verification
     */
    data object Timeclock : NavRoute("timeclock/{venueId}/{pin}?fromHome={fromHome}&autoAction={autoAction}") {
        fun createRoute(venueId: String, pin: String, fromHome: Boolean = false, autoAction: String = "") =
            "timeclock/$venueId/$pin?fromHome=$fromHome&autoAction=$autoAction"
    }

    /**
     * Home screen - Main dashboard after login
     */
    data object Home : NavRoute("home")

    /**
     * Fast Payment Entry screen - Dedicated screen for entering fast payment amount
     * Replaces modal-based amount input with full-screen navigation
     */
    data object FastPaymentEntry : NavRoute("fast_payment_entry")

    /**
     * Checkout screen - Unified cart inspired by avoqado-android.
     * 4 tabs: Teclado, Shortcuts, Todos los productos, Configurar.
     * Runs in parallel with FastPaymentEntry. «Órdenes» (OrderingWelcome/Menu/OrderList/FloorPlan) se quitó el 20-nov (D34).
     */
    data object Checkout : NavRoute("checkout")

    /**
     * Shifts screen - Shift management (open/close shifts)
     */
    data object Shifts : NavRoute("shifts")

    /**
     * Settings screen
     */
    data object Settings : NavRoute("settings")

    /**
     * Payment screen - EMV chip card payment with online authorization
     */
    data object Payment : NavRoute("payment")

    /**
     * SuperAdmin screen - Testing and debugging tools
     * Access limited to superadmin users
     */
    data object SuperAdmin : NavRoute("superadmin")

    /**
     * Reports screen - Sales analytics and reports dashboard
     * Shows sales summary, payment breakdown, and shift history
     */
    data object Reports : NavRoute("reports")

    /**
     * Historical Period Detail screen - Detailed view of a single historical period
     * Shows complete metrics, comparisons, and payment method breakdown
     *
     * Navigation pattern: Reports → HistoricalPeriodDetail
     *
     * Period data is passed via ViewModel instead of navigation args to avoid:
     * - URL encoding issues with BigDecimal/Instant
     * - Navigation arg size limits
     * - Complex serialization logic
     */
    data object HistoricalPeriodDetail : NavRoute("historical_period_detail")

    /**
     * Payments screen - Payment history with pagination and filters
     * Shows complete payment transaction history with date range and method filters
     *
     * Pattern: Toast POS + Square Terminal
     * - Paginated list (20 items per page)
     * - Date range filter (7d, 30d, 90d, all time)
     * - Payment method filter (CASH, CARD, all)
     */
    data object Payments : NavRoute("payments?autoOpenPaymentId={autoOpenPaymentId}&solicitud={solicitud}&importe={importe}&propina={propina}") {
        val argumentos get() = listOf("autoOpenPaymentId", "solicitud", "importe", "propina").map { navArgument(it) { type = NavType.StringType; nullable = true; defaultValue = null } }

        /**
         * Build a Payments route URL. Pass [autoOpenPaymentId] to auto-open
         * the detail bottom sheet for that payment as soon as the list
         * finishes loading — used as a deep-link from the post-payment
         * success screen so the operator lands directly on the just-made
         * payment with refund options visible.
         *
         * [solicitud] distingue cada vez que la caja pide la devolución: la hoja se abre sola una vez por solicitud, y la segunda del
         * mismo pago también la abre.
         *
         * [importe] y [propina], en centavos: lo que se eligió en la caja para reembolsar (hz:15ec4b14:D7).
         */
        fun createRoute(autoOpenPaymentId: String? = null, solicitud: String? = null, importe: Long? = null, propina: Int? = null): String {
            return if (autoOpenPaymentId.isNullOrBlank()) {
                "payments"
            } else {
                "payments?autoOpenPaymentId=$autoOpenPaymentId" + solicitud?.let { "&solicitud=${Uri.encode(it)}" }.orEmpty() +
                    importe?.let { "&importe=$it" }.orEmpty() + propina?.let { "&propina=$it" }.orEmpty()
            }
        }
    }

    /**
     * Support screen - Help and support resources
     * Provides contact information, FAQs, documentation links, and app info
     *
     * Pattern: Toast POS + Square Terminal help screens
     * - Contact options (email, phone, WhatsApp)
     * - Quick actions (report bug, request feature)
     * - FAQ section
     * - App version and device information
     */
    data object Support : NavRoute("support")

    /**
     * Self-Update screen - Check and install app updates
     * Allows updating the app directly via Blumon SDK without using Blumon app
     *
     * Flow: CheckVersion → Download → Install via PAX SDK
     *
     * Note: After successful installation, terminal goes to PAX home menu
     */
    data object SelfUpdate : NavRoute("self_update")

    /**
     * Split by Product screen - Select specific products to pay
     * Used when splitting payment by selecting individual items
     *
     * @param orderId Order unique identifier
     */
    data object SplitByProduct : NavRoute("split_by_product/{orderId}") {
        fun createRoute(orderId: String) = "split_by_product/$orderId"
    }

    /**
     * Split by Person screen - Split order equally among N people
     * Used when splitting payment evenly among party members
     *
     * @param orderId Order unique identifier
     */
    data object SplitByPerson : NavRoute("split_by_person/{orderId}") {
        fun createRoute(orderId: String) = "split_by_person/$orderId"
    }

    /**
     * Refund Confirmation screen - Review and confirm refund before processing
     * User reviews refund details before card is presented
     *
     * Pattern: Square POS refund flow
     * - Select refund reason
     * - Confirm amount (full or partial)
     * - Present same card for refund
     *
     * @param paymentId Original payment ID to refund
     *
     * Note: Full Payment object is passed via savedStateHandle (too many fields for URL args)
     */
    data object RefundConfirmation : NavRoute("refund_confirmation/{paymentId}") {
        fun createRoute(paymentId: String) = "refund_confirmation/$paymentId"
    }

    /**
     * Messages screen - Full message inbox with filters and pagination
     * Shows all messages delivered to this terminal with filter chips (All, Unread, Read)
     */
    data object Messages : NavRoute("messages")

    // ==================== KIOSK MODE ROUTES ====================

    /**
     * Kiosk Welcome screen - "Touch to Start" entry point
     * Fullscreen customer-facing welcome with venue branding
     *
     * Contains hidden exit gesture (5 taps on logo) for staff
     */
    data object KioskWelcome : NavRoute("kiosk/welcome")

    /**
     * Kiosk Menu screen - Self-service product selection
     * Grid of products with category filter bar and floating cart button
     *
     * Pattern: McDonald's kiosk style
     * - Category bar at top
     * - Large product cards with photos
     * - Floating cart FAB with item count
     */
    data object KioskMenu : NavRoute("kiosk/menu")

    /**
     * Kiosk Cart screen - Order summary before payment
     * Shows cart items with +/- controls, total, and "Pay Now" button
     */
    data object KioskCart : NavRoute("kiosk/cart")

    /**
     * Kiosk Success screen - Thank you after payment
     * Shows order number and auto-resets to welcome after countdown
     *
     * @param orderNumber Display order number for customer
     */
    data object KioskSuccess : NavRoute("kiosk/success/{orderNumber}") {
        fun createRoute(orderNumber: String) = "kiosk/success/$orderNumber"
    }

    // ==================== TRAINING / LMS ROUTES ====================

    /**
     * Training list screen - Shows available training modules
     * Card list with progress tracking and required badges
     */
    data object Trainings : NavRoute("trainings")

    /**
     * Training step viewer - Step-by-step training with media
     * Navigates to quiz after last step if quiz exists
     *
     * @param trainingId Training module identifier
     */
    data object TrainingViewer : NavRoute("training_viewer/{trainingId}") {
        fun createRoute(trainingId: String) = "training_viewer/$trainingId"
    }

    // ==================== SERIALIZED INVENTORY ROUTES ====================

    /**
     * Serialized Sale screen - Quick sell flow for serialized items
     * Scan barcode → Enter price → Create order → Payment
     *
     * Used for telecom SIMs, jewelry, electronics with unique serial numbers.
     * Flow: Barcode → Price → Payment (skips tip/review based on module config)
     */
    data object SerializedSale : NavRoute("serialized_sale")

    /**
     * AngelPay Payment screen - Payment via AngelPay SDK on Nexgo terminals
     * with app-to-app fallback for rollout safety.
     * Isolated from Blumon PaymentScreen — separate ViewModel and state machine.
     */
    data object AngelPayPayment : NavRoute("angelpay_payment")

    /**
     * Unified processor transactions screen (superadmin, TOTP). Read-only since D3 (13-nov): history and tickets; cancelling
     * or refunding goes through Pagos → Reembolso (`RecordAngelPayRefundUseCase`).
     */
    data object PaymentTransactions : NavRoute("payment_transactions/{processorType}") {
        fun createRoute(processorType: String): String = "payment_transactions/$processorType"
    }

    /**
     * My Sales screen - Promoter's serialized item sales history
     * Shows sales grouped by day with monthly totals
     *
     * Used by promoters to track their SIM/serialized item sales.
     */
    data object MySales : NavRoute("my_sales")

    /**
     * My Commissions ("Mis Comisiones") — the promoter's own cash-out balance +
     * same-day withdrawal. Gated by SERIALIZED_INVENTORY + cash-out:view_own.
     */
    data object MyCommissions : NavRoute("my_commissions")

    /**
     * Sale Correction screen — re-upload rejected documentation for a sale.
     *
     * Reached from "Mis Ventas" when the promoter taps a sale flagged
     * "Revisar documentación" (back-office rejected the proof-of-sale photos).
     * Loads the existing SaleVerification by id, shows the rejection reasons,
     * and lets the promoter re-take photos on the SAME sale (no duplicate).
     */
    data object SaleCorrection : NavRoute("sale_correction/{verificationId}") {
        fun createRoute(verificationId: String): String = "sale_correction/$verificationId"
    }

    /**
     * Serialized Inventory Register screen - Batch registration of items
     * Select category → Scan multiple barcodes → Register batch
     *
     * Used for "Alta de Productos" flow to add inventory.
     * Allows registering multiple serial numbers at once.
     */
    data object SerializedInventoryRegister : NavRoute("serialized_inventory_register")

    /**
     * Mis SIMs screen - Promoter's SIM custody inbox.
     *
     * Shows SIMs assigned by the Supervisor in three groupings:
     *  - Pendientes de aceptar (PROMOTER_PENDING) — requires accept/reject.
     *  - En mi poder (PROMOTER_HELD) — sellable inventory.
     *  - Vendidos hoy (SOLD in venue TZ).
     *
     * Gated by: role == WAITER && isSerializedInventoryMode &&
     * permission "tpv-sim-custody:accept". Reached from WelcomeScreen tile
     * and from the "SIM no aceptado" dialog in SerializedSaleViewModel.
     */
    data object MisSims : NavRoute("mis_sims")

    /**
     * «Pedidos por pagar» (tienda híbrida): los folios por pagar y por entregar, y la pantalla de un folio con «Cobrar».
     * Se entra por el recuadro del inicio.
     */
    data object PorPagar : NavRoute("por_pagar")

    /** hz:0e9fdf20:D11: «Cuentas por cobrar»: la cuenta de una cita que ya llegó y las de «Pagar después». Se entra por el inicio. */
    data object CuentasPorCobrar : NavRoute("cuentas_por_cobrar")

    /**
     * Tienda híbrida, parte 2 (P2): «Saldo o tarjeta de regalo» al cobrar un folio. Lo abre «Pedidos por pagar» con el folio releído
     * (llave `aperturaDeSaldo` en su entrada); al pagar todo vuelve a la lista y, si falta, abre el cobro de siempre por lo que falta.
     */
    data object SaldoDeRegalo : NavRoute("saldo_de_regalo")

    /**
     * Mesas — entry point for the new table-service module (`features/tables/`).
     *
     * Isolated from `features/ordering/` (legacy) and `features/checkout/` (Cobrar);
     * see `docs/superpowers/plans/2026-07-24-tpv-plan-c-modulo-mesas.md`. Only
     * reachable when `TpvSettings.restaurantModeEnabled` is ON, which also hides
     * the legacy "Órdenes" tile (spec D-4) — the two never coexist.
     *
     * Mounted (Plan C, Task 6): `TablesScreen` — canvas ⇄ lista, read-only
     * plano (editing lives in the dashboard). See `AppNavigation.kt`.
     */
    data object Tables : NavRoute("tables")

    /**
     * `TableOrderScreen` (Plan C, Task 7) — lo ya enviado a cocina (por
     * rondas) vs lo pendiente. Sin argumentos: lee la mesa activa de
     * `TableSession` (singleton), igual patrón que `Tables` no necesita un
     * `tableId` porque el plano entero se vuelve a pedir. Reachable SOLO tras
     * "Abrir mesa y ordenar" / "Ver cuenta" en `TableSheet`
     * (`TablesViewModel.openTableAndOrder`/`viewExistingCheck`).
     */
    data object TableOrder : NavRoute("table_order")

    /**
     * `TableMenuScreen` (Plan C, Task 7) — catálogo para armar la ronda,
     * empujado sobre `TableOrder` en el back stack (paso a paso, no dos
     * paneles). Escribe en `PendingRoundCart` (singleton compartido); "Listo"
     * regresa a `TableOrder` con el back stack normal (`popBackStack`).
     */
    data object TableMenu : NavRoute("table_menu")

    /**
     * `TableCheckoutScreen` (Plan C, Task 8) — la costura hacia el pago. Sin
     * argumentos: lee la mesa/orden activa de `TableSession`, mismo criterio
     * que `TableOrder`/`TableMenu`. EFECTIVO se resuelve DENTRO de esta
     * pantalla (nunca navega); TARJETA navega a `getPaymentRoute()` con
     * `entryPoint=tables` en el `savedStateHandle` (ver `AppNavigation.kt`) —
     * "Cobrar" en sí (`PaymentScreen`/`AngelPayPaymentScreen`) queda
     * intocado, regla dura del founder.
     */
    data object TableCheckout : NavRoute("table_checkout")

    companion object {
        /**
         * 🔴 Dónde se pinta el aviso de cobros sin confirmar, y por qué son TRES y no una.
         *
         * Desde F0 una obligación pendiente cerca su VENTA y ya no apaga la terminal, así que el
         * negocio sigue cobrando — y con eso vuelve a caber recobrar la misma venta entrando por
         * otra puerta. Las dos puertas las midió Codex el 2026-09-12: **Pago rápido**, que no
         * lleva orden y por tanto no tiene cerca, y el **carrito**, que al volver crea una orden
         * NUEVA con otra identidad. En el Inicio el aviso llega cuando el cajero ya pasó.
         *
         * Vive aquí, con las rutas de verdad, para que una prueba pueda vigilarlo: dentro del
         * composable nadie lo alcanzaba. Ver `AvisoDeCobrosPendientes`.
         *
         * `by lazy` (D661): este companion se inicializa con la clase `NavRoute`, y la primera ruta que se toque
         * inicializa antes a `NavRoute`. Si era una de las de este conjunto, su `INSTANCE` todavía era null y
         * la clase entera fallaba (`ExceptionInInitializerError`). Perezoso, se arma ya con las rutas listas.
         */
        val RUTAS_QUE_AVISAN_DE_COBROS_PENDIENTES: Set<String> by lazy {
            setOf(Home.route, FastPaymentEntry.route, Checkout.route)
        }

        /**
         * D661 (Ruling 68, enmendado): donde la cajera NO puede usar la terminal, ni hay banda de los pedidos pagados en línea ni
         * la caja se anuncia como «puedo avisar»: antes de la sesión (arranque, activación, entrada, checador) y el kiosco (legacy).
         * El bloqueo y el mantenimiento de la app cuentan igual, pero no son rutas: los mira el vigía.
         */
        val RUTAS_SIN_AVISO_DE_PAGADOS_EN_LINEA: Set<String> by lazy {
            setOf(
                Splash.route, Activation.route, Login.route, Timeclock.route,
                KioskWelcome.route, KioskMenu.route, KioskCart.route, KioskSuccess.route,
            )
        }

        /**
         * D661 (Ruling 68, enmendado): el cobro con tarjeta. Ahí la banda se esconde sólo MIENTRAS hay una venta en curso. Ruling 106: también
         * la confirmación de una devolución, donde la Nexgo le pide a AngelPay devolver (en la PAX se devuelve en `Payment`): mientras
         * la devolución está en curso, ni banda ni «Ver» (sacar la pantalla cancelaba la devolución a media llamada); terminada, como el recibo.
         */
        val RUTAS_DEL_COBRO_CON_TARJETA: Set<String> by lazy { setOf(Payment.route, AngelPayPayment.route, RefundConfirmation.route) }
    }
}
