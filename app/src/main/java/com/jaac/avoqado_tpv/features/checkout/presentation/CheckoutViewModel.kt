package com.jaac.avoqado_tpv.features.checkout.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.core.printer.ReportPaymentBlock
import com.jaac.avoqado_tpv.features.checkout.domain.model.conPreciosDeHoy
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaGuardadaVista
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.core.data.network.textoDePermiso
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import com.jaac.avoqado_tpv.core.data.local.dao.ProductCategoryDao
import com.jaac.avoqado_tpv.core.data.local.dao.ProductDao
import com.jaac.avoqado_tpv.core.data.local.mappers.toCategoryDomain
import com.jaac.avoqado_tpv.core.data.local.mappers.toCategoryEntities
import com.jaac.avoqado_tpv.core.data.local.mappers.toDomain
import com.jaac.avoqado_tpv.core.domain.variantes.EntradaDeCatalogo
import com.jaac.avoqado_tpv.core.domain.variantes.Familia
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.core.util.cosaQueSeReserva
import com.jaac.avoqado_tpv.features.checkout.data.ActiveCartState
import com.jaac.avoqado_tpv.features.checkout.data.ImpresoraDeVentaGuardada
import com.jaac.avoqado_tpv.features.checkout.data.VentaLocalYaGuardadaException
import com.jaac.avoqado_tpv.features.checkout.domain.CaminoDelCobro
import com.jaac.avoqado_tpv.features.checkout.domain.armarPedidoParaMobile
import com.jaac.avoqado_tpv.features.checkout.domain.giroSinComida
import com.jaac.avoqado_tpv.features.checkout.domain.caminoDelCobro
import com.jaac.avoqado_tpv.features.checkout.domain.pasaALaVentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.grossLineCents
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.MosaicShortcut
import com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload
import com.jaac.avoqado_tpv.features.checkout.domain.model.ReferidoDeLaVenta
import com.jaac.avoqado_tpv.features.checkout.domain.model.SavedCart
import com.jaac.avoqado_tpv.features.checkout.domain.model.SavedCartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.SavedDiscount
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.model.alCambiarDeCliente
import com.jaac.avoqado_tpv.features.checkout.domain.model.hasProductItems
import com.jaac.avoqado_tpv.features.checkout.domain.model.quitadas
import com.jaac.avoqado_tpv.features.checkout.domain.repository.MosaicRepository
import com.jaac.avoqado_tpv.features.checkout.domain.repository.SavedCartsRepository
import com.jaac.avoqado_tpv.features.checkout.domain.repository.CuentasDelAparato
import com.jaac.avoqado_tpv.features.checkout.domain.repository.VentaSinRedRepository
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir
import com.jaac.avoqado_tpv.features.ordering.data.dto.AnticipoSinUsarDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.CuentaDeCitaDto
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerRepository
import com.jaac.avoqado_tpv.features.ordering.domain.DescuentoDelCliente
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.ordering.domain.comoDescuento
import com.jaac.avoqado_tpv.features.ordering.domain.llaveDelDescuentoDelCliente
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductCategory
import com.jaac.avoqado_tpv.features.ordering.domain.ProductRepository
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsItem
import com.jaac.avoqado_tpv.features.ordering.data.repository.TEXTO_CUPON_SIN_RED_AL_VALIDAR
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest
import com.jaac.avoqado_tpv.features.payment.domain.model.OrderNumberFormatter
import com.jaac.avoqado_tpv.features.tables.domain.PreciosCambiaronException
import com.jaac.avoqado_tpv.features.tables.domain.avisoDeCambioDePrecio
import com.jaac.avoqado_tpv.features.tables.domain.enCentavosLong
import com.jaac.avoqado_tpv.features.referrals.domain.model.ValidationResult as ReferralValidationResult
import com.jaac.avoqado_tpv.features.referrals.domain.usecase.ValidateReferralUseCase
import com.jaac.avoqado_tpv.features.referrals.presentation.ReferralCaptureUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import com.jaac.avoqado_tpv.features.payment.presentation.components.NO_SE_PUDO_BUSCAR_CLIENTE
import com.jaac.avoqado_tpv.features.payment.presentation.components.porQueNoSeBusco
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import com.jaac.avoqado_tpv.features.payment.domain.sync.PERMANENT_HTTP_CODES
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject

/**
 * State machine for the unified Checkout screen.
 *
 * Phase 1 scope: in-memory cart manipulation, product cache, saved carts, and
 * a bridge to [ActiveCartState] so the home screen knows there's an active
 * cart. Customer + staff selection arrive in Phase 4. Order creation and
 * `PaymentFlowOrigin` routing arrive in Phase 5.
 */
data class AvisoSinConexion(val sinRed: Boolean, val guardadas: Int, val conProblema: Int, val cuentasPorRevisar: Int = 0) {
    val texto: String get() {
        val ventas = if (guardadas == 1) "1 venta guardada" else "$guardadas ventas guardadas"
        val principal = when {
            sinRed -> "Sin conexión · $ventas"
            guardadas > 0 -> "Subiendo $ventas"
            else -> null
        }
        val cuentas = if (cuentasPorRevisar == 1) "1 cuenta" else "$cuentasPorRevisar cuentas"
        return listOfNotNull(
            principal,
            "$conProblema con problema".takeIf { conProblema > 0 },
            "Revisa $cuentas en «Cuentas por cobrar»".takeIf { cuentasPorRevisar > 0 },
        ).joinToString(" · ")
    }
}

/** D1 · por qué el descuento que el negocio le asignó al cliente no está puesto en la cuenta (la pantalla lo pinta bajo el cliente). */
sealed interface AvisoDescuentoDelCliente {
    /** «<Nombre> tiene <valor> de descuento. Tu puesto no puede aplicarlo.» + «Pedir autorización» si [puedePedirPin]. */
    data class SinPermiso(val nombre: String, val valor: String, val puedePedirPin: Boolean) : AvisoDescuentoDelCliente
    /** «<Nombre> tiene <valor> de descuento.» + «Usar el de <Nombre>»: la cuenta ya trae otro descuento y no se pisa. */
    data class YaHayOtro(val nombre: String, val valor: String) : AvisoDescuentoDelCliente
    /** «Sin conexión: no se puede pedir autorización ahora.» */
    data object SinRedParaPin : AvisoDescuentoDelCliente
}

/**
 * hz:0e9fdf20:D1 · Un anticipo en línea del cliente elegido: [sinUsar], o ya descontado en la cuenta de su cita. [corto] sale junto al
 * teclado, donde cada renglón le quita alto a las teclas; [completo], en la hoja de la cuenta, y si está sin usar, seguido de qué hacer
 * ([AvisosDeAnticipo]), con la misma [palabra]. Con [soloCon], sale sólo mientras la venta traiga uno de esos productos o un importe
 * suelto, que no dice qué es.
 */
data class AvisoDeAnticipo(
    val corto: String,
    val completo: String,
    val sinUsar: Boolean = true,
    val soloCon: List<String>? = null,
    val palabra: String = "anticipo",
)

/** hz:0e9fdf20:D4 · Lo que se paga al reservar es un «depósito»; lo que se paga después, un «anticipo». */
private fun palabra(pagadoAlReservar: Boolean) = if (pagadoAlReservar) "depósito" else "anticipo"

/** `<Nombre>` de los textos del descuento del cliente: su nombre de pila; si está en blanco, su apellido, teléfono o correo; si nada, «El cliente». */
internal fun nombreParaElDescuento(c: Customer?): String =
    listOfNotNull(c?.firstName, c?.lastName, c?.phone, c?.email).map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "El cliente"

/** `10 %`, `12.5 %` (sin ceros de más) o `$50.00`, como lo leen los avisos del descuento del cliente. */
fun textoDelValor(d: DescuentoDelCliente): String = when (d.tipo) {
    DiscountType.PERCENTAGE -> BigDecimal.valueOf(d.valor).stripTrailingZeros().toPlainString() + " %"
    DiscountType.FIXED -> ReportPaymentBlock.money(BigDecimal.valueOf(d.valor))
}

/**
 * hz:0e9fdf20:D1 · Lo que lee quien va a cobrarle a un cliente que ya pagó en línea el anticipo de su cita de hoy, con la hora del
 * negocio. `null` si el importe o la hora no se leen (Gson deja en null lo que no venga): sin dato seguro no hay aviso.
 */
internal fun textoDelAnticipo(a: AnticipoSinUsarDto, zona: ZoneId, cosa: String = "cita"): AvisoDeAnticipo? = runCatching {
    val importe = ReportPaymentBlock.money(BigDecimal(a.amount))
    val hora = horaDeLaCita(a.startsAt, zona)
    val nombre = a.guestName?.trim()?.takeIf { it.isNotEmpty() }
    val palabra = palabra(a.paidWhenBooking)
    AvisoDeAnticipo(
        corto = "No le cobres completo: ${nombre ?: "este cliente"} trae $importe de $palabra de su $cosa de hoy.",
        completo = "${nombre ?: "Este cliente"} trae $importe de $palabra ($cosa de hoy, $hora).",
        palabra = palabra,
    )
}.getOrNull()

/** «4:00 p. m.», a mano: el «p. m.» de Android cambia de una versión a otra. */
private fun horaDeLaCita(startsAt: String, zona: ZoneId): String = Instant.parse(startsAt).atZone(zona).run {
    "${(hour + 11) % 12 + 1}:${minute.toString().padStart(2, '0')} ${if (hour < 12) "a. m." else "p. m."}"
}

/**
 * hz:0e9fdf20:D1 · Su anticipo ya está descontado en la cuenta de su cita: cobrarle aquí ese servicio sería cobrárselo dos veces. Si falta
 * por cobrar, sale siempre; ya cobrada, sólo si la venta trae un servicio de la cita o un importe suelto. El SERVIDOR también manda «0» si
 * lo cobrado se reembolsó: por eso dice qué hacer entonces. `null` como en [textoDelAnticipo].
 */
internal fun textoDeLaCuenta(c: CuentaDeCitaDto, zona: ZoneId, cosa: String = "cita"): AvisoDeAnticipo? = runCatching {
    val falta = BigDecimal(c.remaining)
    val hora = horaDeLaCita(c.startsAt, zona)
    val cita = "$cosa de ${c.guestName?.trim()?.takeIf { it.isNotEmpty() } ?: "este cliente"}"
    val citaConHora = "$cita de hoy ${if (hora.startsWith("1:")) "a la" else "a las"} $hora"
    if (falta.signum() > 0) {
        val donde = if (c.isTableOrder == true) "«Mesas»" else "«Cuentas por cobrar»"
        val folio = c.orderNumber?.trim()?.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
        AvisoDeAnticipo(
            corto = "No cobres aquí la $cita: su cuenta está en $donde.",
            completo = "La cuenta de la $citaConHora ya está abierta, con su ${palabra(c.paidWhenBooking)} descontado: " +
                "faltan ${ReportPaymentBlock.money(falta)}. En el inicio, toca $donde y cóbrala ahí$folio. " +
                "Si ${if (cosa == "reserva") "algo de esa cuenta" else "su servicio"} está en esta venta, quítalo.",
            sinUsar = false,
        )
    } else {
        AvisoDeAnticipo(
            corto = "La $cita de hoy ya se cobró.",
            completo = "La $citaConHora ya se cobró. Si es la que estás cobrando, quítala de esta venta. " +
                "Si se la reembolsaron, cobra sólo lo que le devolvieron.",
            sinUsar = false,
            soloCon = c.productIds.orEmpty(),
        )
    }
}.getOrNull()

@HiltViewModel
class CheckoutViewModel @Inject constructor(
    private val productRepository: ProductRepository,
    private val customerRepository: CustomerRepository,
    private val orderRepository: OrderRepository,
    private val discountRepository: DiscountRepository,
    private val savedCartsRepository: SavedCartsRepository,
    private val mosaicRepository: MosaicRepository,
    private val activeCartState: ActiveCartState,
    private val secureStorage: SecureStorage,
    private val validateReferralUseCase: ValidateReferralUseCase,
    private val productDao: ProductDao,
    private val productCategoryDao: ProductCategoryDao,
    private val catalogoGuardado: CatalogoGuardado,
    private val connectionStateManager: ConnectionStateManager,
    /** 💵 «Cobrar» sin red: el carrito a medias, la venta en $0 y el turno guardado, en el aparato. */
    private val ventaSinRed: VentaSinRedRepository,
    private val impresoraDeVentaGuardada: ImpresoraDeVentaGuardada,
    private val pendingPaymentDao: PendingPaymentDao,
    private val permissionsRepository: PermissionsRepository,
    private val autorizacionDeGerente: AutorizacionDeGerente,
    private val ponAutomaticos: PonAutomaticos,
) : ViewModel() {

    /**
     * 🔒 «Venta en preparación»: `true` mientras corren [prepareForPayment] o [createPayLaterOrder]. Ahí el ViewModel rechaza toda
     * mutación del carrito y la pantalla no responde (pestañas, cuadrícula, «Preparando…»), así que al terminar sólo se vacía lo que viajó.
     */
    private val _avisoSinConexion = MutableStateFlow<AvisoSinConexion?>(null)
    val avisoSinConexion: StateFlow<AvisoSinConexion?> = _avisoSinConexion.asStateFlow()
    private val _ventaSinMostrar = MutableStateFlow<VentaGuardadaVista?>(null)
    val ventaSinMostrar: StateFlow<VentaGuardadaVista?> = _ventaSinMostrar.asStateFlow()
    private val _canCompItems = MutableStateFlow(false)
    val canCompItems: StateFlow<Boolean> = _canCompItems.asStateFlow()
    private val _canApplyDiscount = MutableStateFlow(false)
    val canApplyDiscount: StateFlow<Boolean> = _canApplyDiscount.asStateFlow()
    private val _canRedeemCoupons = MutableStateFlow(false)
    val canRedeemCoupons: StateFlow<Boolean> = _canRedeemCoupons.asStateFlow()
    private val _errorRecuperacion = MutableStateFlow<String?>(null)
    val errorRecuperacion: StateFlow<String?> = _errorRecuperacion.asStateFlow()
    val sinRed: StateFlow<Boolean> = connectionStateManager.connectionState.map { !it.hasInternet }
        .stateIn(viewModelScope, SharingStarted.Eagerly, !connectionStateManager.hasInternet())
    private var permisosDe: Pair<String?, String?>? = null
    private var permisosJob: Job? = null
    private var contadoresJob: Job? = null
    private var recuperacionJob: Job? = null
    private var venueObservado: String? = null
    private var recuperacionVerificada = false

    private val candado = CandadoDeVenta()
    val ventaEnPreparacion: StateFlow<Boolean> = candado.activo

    /** Un aviso para el cajero (p. ej. «Recuperamos la venta que estaba a medias»); la pantalla lo muestra y llama [avisoMostrado]. */
    private val _aviso = MutableStateFlow<String?>(null)
    val aviso: StateFlow<String?> = _aviso.asStateFlow()

    private val _ventaEnCeroGuardada = MutableStateFlow<VentaLocal?>(null)
    val ventaEnCeroGuardada: StateFlow<VentaLocal?> = _ventaEnCeroGuardada.asStateFlow()

    fun cerrarVentaEnCero() {
        _ventaEnCeroGuardada.value = null
    }

    fun avisoMostrado() {
        _aviso.value = null
    }

    private val _cartState = MutableStateFlow(
        // Pre-seed the staff who logged in so the cart panel shows a real name
        // instead of "Staff" placeholder. PIN-based reassignment is out of
        // scope for this ola.
        CartState(
            selectedStaffId = secureStorage.getStaffId().orEmpty(),
            selectedStaffName = secureStorage.getStaffName().orEmpty().ifBlank { "Staff" },
        ),
    )
    val cartState: StateFlow<CartState> = _cartState.asStateFlow()

    private val _selectedCustomer = MutableStateFlow<Customer?>(null)
    val selectedCustomer: StateFlow<Customer?> = _selectedCustomer.asStateFlow()

    private val _avisoDescuentoDelCliente = MutableStateFlow<AvisoDescuentoDelCliente?>(null)
    val avisoDescuentoDelCliente: StateFlow<AvisoDescuentoDelCliente?> = _avisoDescuentoDelCliente.asStateFlow()

    /**
     * hz:0e9fdf20:D1 · Los anticipos en línea del cliente elegido, ya en texto y en el orden en que importan: sin usar, con cuenta por
     * cobrar y con cuenta ya cobrada. Sale de [_selectedCustomer], así que cubre también la venta a medias que vuelve; al cambiar de
     * cliente se vacía al instante y la consulta anterior se cancela. Es sólo un aviso: sin red no se pregunta, y un fallo o más de 5 s
     * no enseñan nada.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val avisosDeAnticipo: StateFlow<List<AvisoDeAnticipo>> = _selectedCustomer
        .map { it?.id }
        .distinctUntilChanged()
        .transformLatest { clienteId ->
            emit(emptyList())
            val venueId = secureStorage.getVenueId()
            if (clienteId == null || venueId == null || !connectionStateManager.hasInternet()) return@transformLatest
            val avisos = try {
                val citas = withTimeoutOrNull(5_000) { customerRepository.anticiposSinUsar(venueId, clienteId) }?.getOrNull()
                val zona = VenueTimeZone.get(secureStorage)
                val cosa = cosaQueSeReserva(secureStorage.getVenueType())
                citas?.deposits.orEmpty().mapNotNull { textoDelAnticipo(it, zona, cosa) } +
                    citas?.accounts.orEmpty().mapNotNull { textoDeLaCuenta(it, zona, cosa) }.sortedBy { it.soloCon != null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList() // un aviso no puede tirar la pantalla de cobro
            }
            emitAll(
                _cartState.map { venta ->
                    val productos = venta.items.map { (it.type as? CartItemType.ProductItem)?.productId } // null: importe suelto
                    avisos.filter { it.soloCon == null || productos.any { id -> id == null || id in it.soloCon } }
                },
            )
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** «Quitar»: vale para esta venta y este cliente; aunque la cajera lo vuelva a elegir, el suyo no se pone solo (el de otro sí). */
    fun quitarDescuentoDelCliente() {
        if (candado.rechaza("quitar el descuento del cliente")) return
        elDelClienteEnCamino?.cancel()
        _cartState.update { c ->
            c.copy(
                orderDiscount = c.orderDiscount.takeUnless { c.descuentoEsDelCliente },
                descuentoEsDelCliente = false,
                descuentosDelClienteQuitados = c.descuentosDelClienteQuitados + listOfNotNull(_selectedCustomer.value?.id),
            )
        }
        _avisoDescuentoDelCliente.value = null
    }

    /** «Usar el de <Nombre>»: reemplaza al otro descuento de cuenta (manual, cupón o referido), si el puesto puede. */
    fun usarDescuentoDelCliente() {
        if (candado.rechaza("usar el descuento del cliente") || necesitaInternet()) return
        soltarDescuentosEnCamino()
        elDelClienteEnCamino = viewModelScope.launch { revisarDescuentoDelCliente(usar = true) }
    }

    /** «Usar el de <Nombre>» o su «Pedir autorización», mientras contestan el permiso o el gerente (ver [soltarDescuentosEnCamino]). */
    private var elDelClienteEnCamino: Job? = null

    /**
     * «Pedir autorización»: el PIN de un gerente para `discounts:apply`, atado a ESTE cliente y a ESTE descuento (el servidor guarda la
     * autorización con esa llave). El token sólo vive en el carrito: viaja con la venta y se va al cambiar de cliente. Necesita red.
     */
    fun pedirAutorizacionDescuentoDelCliente() {
        if (candado.rechaza("pedir autorización del descuento")) return
        if (!connectionStateManager.hasInternet()) {
            _avisoDescuentoDelCliente.value = AvisoDescuentoDelCliente.SinRedParaPin
            return
        }
        if (elDelClienteEnCamino?.isActive == true) return
        val cliente = _selectedCustomer.value ?: return
        val d = cliente.descuentoDelCliente ?: return
        val venueId = secureStorage.getVenueId() ?: return
        soltarDescuentosEnCamino()
        elDelClienteEnCamino = viewModelScope.launch {
            val auth = try {
                autorizacionDeGerente.paraPermiso(
                    venueId, PERMISO_DESCUENTO, PERMISO_DESCUENTO, "Descuento de ${nombreParaElDescuento(cliente)}",
                    llaveDelDescuentoDelCliente(cliente.id, d.discountId),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "No se pudo pedir la autorización del descuento del cliente")
                _aviso.value = "No se pudo pedir la autorización. Intenta otra vez"
                null
            }
            // Llegó tarde: la autorización es de ese cliente y ese descuento, no del que esté elegido ahora.
            if (yaNoEs(cliente)) return@launch
            // Autorizado, se pone. Si no (cancelado, PIN apagado, error), la venta no se toca: sólo su aviso, sin el botón si el PIN se apagó.
            if (auth is Autorizacion.ConPin || auth is Autorizacion.NoHaceFalta) {
                revisarDescuentoDelCliente(usar = true, autorizacion = (auth as? Autorizacion.ConPin)?.token)
            } else {
                avisarSinPermiso(cliente, d, usar = true)
            }
        }
    }

    /**
     * D1: pone el descuento del cliente elegido o deja el aviso de por qué no. No pisa otro descuento de cuenta salvo con [usar], ni
     * vuelve a ponerlo tras «Quitar». Con [soloAviso] (al restaurar el carrito) no cambia lo que viaja: la llave de la venta sale de ahí.
     * [autorizacion] es el token del PIN del gerente: se guarda en el carrito junto con el descuento, en el mismo cambio.
     */
    private suspend fun revisarDescuentoDelCliente(usar: Boolean = false, soloAviso: Boolean = false, autorizacion: String? = null) {
        val cliente = _selectedCustomer.value
        val d = cliente?.descuentoDelCliente
        if (cliente == null || d == null || (cliente.id in _cartState.value.descuentosDelClienteQuitados && !usar)) {
            _avisoDescuentoDelCliente.value = null
            return
        }
        val nombre = nombreParaElDescuento(cliente)
        val valor = textoDelValor(d)
        val puede = autorizacion != null || _cartState.value.autorizacionDelDescuento != null ||
            permissionsRepository.hasPermission(PERMISO_DESCUENTO)
        currentCoroutineContext().ensureActive()
        // Llegó tarde: otro cliente (o el mismo, ya con otro descuento), le dieron «Quitar» mientras se revisaba el permiso (Codex r7
        // #2), o la venta ya se está preparando (lo que viaja no cambia).
        if (yaNoEs(cliente) || quitadoMientras(cliente.id, usar) ||
            (!soloAviso && candado.rechaza("poner el descuento del cliente"))
        ) return
        val cart = _cartState.value
        if (!usar && !cart.descuentoEsDelCliente && (cart.orderDiscount != null || cart.hayDescuentoAMano)) {
            _avisoDescuentoDelCliente.value = AvisoDescuentoDelCliente.YaHayOtro(nombre, valor)
            return
        }
        if (!puede) return avisarSinPermiso(cliente, d, usar)
        _avisoDescuentoDelCliente.value = null
        if (soloAviso) return
        _cartState.update {
            it.sinDescuentoAMano().copy(
                orderDiscount = d.comoDescuento(),
                descuentoEsDelCliente = true,
                autorizacionDelDescuento = autorizacion ?: it.autorizacionDelDescuento,
                descuentosDelClienteQuitados = it.descuentosDelClienteQuitados - cliente.id,
            )
        }
    }

    private suspend fun avisarSinPermiso(cliente: Customer, d: DescuentoDelCliente, usar: Boolean) {
        val pin = secureStorage.getVenueId()?.let { autorizacionDeGerente.pinPrendido(it) }
        currentCoroutineContext().ensureActive()
        if (yaNoEs(cliente) || quitadoMientras(cliente.id, usar)) return
        _avisoDescuentoDelCliente.value =
            AvisoDescuentoDelCliente.SinPermiso(nombreParaElDescuento(cliente), textoDelValor(d), puedePedirPin = pin != false)
    }

    private fun yaNoEs(cliente: Customer) = _selectedCustomer.value.let {
        it?.id != cliente.id || it.descuentoDelCliente?.discountId != cliente.descuentoDelCliente?.discountId
    }

    private fun quitadoMientras(clienteId: String, usar: Boolean) = !usar && clienteId in _cartState.value.descuentosDelClienteQuitados

    private val _customerSearchQuery = MutableStateFlow("")
    val customerSearchQuery: StateFlow<String> = _customerSearchQuery.asStateFlow()

    private val _customerResults = MutableStateFlow<List<Customer>>(emptyList())
    val customerResults: StateFlow<List<Customer>> = _customerResults.asStateFlow()

    private val _isSearchingCustomers = MutableStateFlow(false)
    val isSearchingCustomers: StateFlow<Boolean> = _isSearchingCustomers.asStateFlow()

    /** hz:2d85d6fc:D13: la última búsqueda no se pudo hacer. Con la lista vacía, no se sabe si el cliente existe. */
    private val _falloBusquedaDeClientes = MutableStateFlow<String?>(null)
    val falloBusquedaDeClientes: StateFlow<String?> = _falloBusquedaDeClientes.asStateFlow()

    // ─────────────────────────────────────────────────────────────────────
    // Referral capture (Plan 5A)
    // ─────────────────────────────────────────────────────────────────────

    private val _referralCode = MutableStateFlow("")
    val referralCode: StateFlow<String> = _referralCode.asStateFlow()

    private val _referralValidation = MutableStateFlow<ReferralCaptureUiState>(ReferralCaptureUiState.Idle)
    val referralValidation: StateFlow<ReferralCaptureUiState> = _referralValidation.asStateFlow()

    private var validacionDelReferido: Job? = null
    private var validacionDelCupon: Job? = null

    /**
     * hz:0dc01bdd:D15 y D16 · La respuesta de «Validar» un referido, «Aplicar cupón» o «Usar el de <Nombre>» es de la venta y del cliente
     * que la pidieron. Hay UNA en camino a la vez: pedir otro descuento suelta la anterior (manda lo último que la cajera tocó), y también se
     * suelta si cambia la venta o el cliente, o si la venta empieza a mandarse. Suelta, ya no pone ni quita nada aunque conteste después.
     * «Quitar» uno ya puesto sólo suelta el del cliente o el referido, según cuál quite; el cupón que se valida sigue.
     */
    private fun soltarDescuentosEnCamino() {
        elDelClienteEnCamino?.cancel()
        elDelClienteEnCamino = null
        validacionDelCupon?.cancel()
        validacionDelCupon = null
        soltarValidacionDelReferido()
    }

    private fun soltarValidacionDelReferido() {
        validacionDelReferido?.cancel()
        validacionDelReferido = null
        if (_referralValidation.value is ReferralCaptureUiState.Validating) _referralValidation.value = ReferralCaptureUiState.Idle
    }

    /** Se va el referido de esta venta: lo escrito, su resultado y la validación que siga en camino. */
    private fun olvidarReferido() {
        soltarValidacionDelReferido()
        _referralCode.value = ""
        _referralValidation.value = ReferralCaptureUiState.Idle
        _cartState.update { it.copy(referido = null) }
    }

    /** El catálogo COMPLETO: con él se arma la venta, así que lo que ya estaba en ella se cobra aunque apaguen su categoría. */
    private val _products = MutableStateFlow<List<Product>>(emptyList())

    /** Lo que se ofrece: sin lo de una categoría desactivada en el panel (hz:d5513640:D1), igual que Mesas y la tienda en línea. */
    val products: StateFlow<List<Product>> = _products
        .map { todos -> todos.filter { it.categoryIsActive } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _categories = MutableStateFlow<List<ProductCategory>>(emptyList())
    val categories: StateFlow<List<ProductCategory>> = _categories
        .map { todas -> todas.filter { it.isActive } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _errorCatalogo = MutableStateFlow<String?>(null)
    val errorCatalogo: StateFlow<String?> = _errorCatalogo.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /**
     * Las familias de variantes (talla/color) del catálogo que Cobro rápido muestra hoy ([products], con lo agotado incluido: un
     * agotado se pinta y al tocarlo avisa), por `groupId`. Se recalculan SOLO cuando cambia [products], no con cada letra de la
     * búsqueda. Cobro rápido pinta primero el catálogo guardado del negocio y luego el de la red: sin red salen de lo guardado.
     */
    val familias: StateFlow<Map<String, Familia<Product>>> = products
        .map { reglasDeCobro.familiasDe(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /**
     * Lo que pinta la búsqueda, reactivo y sin llamar a la red por letra. Case- AND accent-insensitive sobre nombre y SKU (no la
     * descripción), con `trim` ("datiles" encuentra "Dátiles", "cafe" encuentra "Café"): [reglasDeCobro] con [normalizeForSearch]. Un
     * nombre (o el de una familia) da la fila de la familia una vez; un SKU da la talla. Texto en blanco: todo el catálogo AGRUPADO (hoy
     * lista todos los productos; con familias, la familia sale en UNA fila y no cada talla suelta), como la cuadrícula.
     */
    val searchResults: StateFlow<List<EntradaDeCatalogo<Product>>> =
        combine(products, familias, _searchQuery) { all, grupos, query -> reglasDeCobro.entradasParaMostrar(all, grupos, query) }
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val savedCarts: StateFlow<List<SavedCart>> = savedCartsRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    /**
     * Shortcuts configured for the current venue. Emits an empty list when no
     * venue is selected — the Shortcuts tab then shows its onboarding empty
     * state.
     */
    val shortcuts: StateFlow<List<MosaicShortcut>> = run {
        val venueId = secureStorage.getVenueId()
        if (venueId.isNullOrBlank()) {
            MutableStateFlow<List<MosaicShortcut>>(emptyList()).asStateFlow()
        } else {
            mosaicRepository.observe(venueId)
                .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
        }
    }

    init {
        // Keep ActiveCartState in sync so other screens can check the cart status.
        viewModelScope.launch {
            _cartState.collect { state ->
                activeCartState.update(state.itemCount, state.totalDisplay)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Cart mutations
    // ─────────────────────────────────────────────────────────────────────

    fun addCustomAmount(name: String, amountCents: Int) {
        if (candado.rechaza("agregar un importe")) return
        if (amountCents <= 0) return
        val item = CartItem(
            type = CartItemType.CustomAmount,
            name = name.ifBlank { "Importe personalizado" },
            unitPriceCents = amountCents,
        )
        _cartState.update { it.copy(items = it.items + item) }
    }

    fun addProduct(
        product: Product,
        quantity: Int = 1,
        modifiers: List<SelectedModifier> = emptyList(),
        itemNote: String? = null,
        automatico: AutomaticoDelRenglon? = automaticoPara(product),
    ) {
        // Cubre la cuadrícula, la búsqueda, la talla/familia, el atajo y el escaneo: todos agregan por aquí.
        if (candado.rechaza("agregar un producto")) return
        if (quantity <= 0) return
        val unitPriceCents = product.price.multiply(BigDecimal(100)).toInt()
        val item = CartItem(
            type = CartItemType.ProductItem(product.id),
            name = product.name,
            subtitle = product.categoryName,
            unitPriceCents = unitPriceCents,
            quantity = quantity,
            imageUrl = product.imageUrl,
            colorHex = product.categoryColor,
            categoryId = product.categoryId,
            selectedModifiers = modifiers,
            itemNote = itemNote,
            // Se congela al agregar: un refresco posterior del catálogo no mueve lo que el cliente vio.
            catalogAt = product.catalogAt,
            automatico = automatico,
            // hz:2eb4740a:D14: con la ficha abierta a las 6:59, la hora es la de su descuento, no la de «Agregar».
            agregadoEn = automatico?.agregadoEn ?: ponAutomaticos.horaDeAgregar(),
        )
        _cartState.update { it.copy(items = it.items + item) }
    }

    /**
     * hz:2eb4740a:D13: el descuento que se le pone solo AHORA. Se decide una vez, al agregarlo; la ficha lo pide al abrirse y ése es el que
     * entra, aunque la hora pase antes de «Agregar».
     */
    fun automaticoPara(product: Product): AutomaticoDelRenglon? =
        ponAutomaticos.para(
            product.id, product.categoryId, product.price.enCentavosLong(), product.catalogAt, _selectedCustomer.value?.customerGroup?.id,
        )

    fun quitarAutomatico(itemId: String) = cambiarAutomatico(itemId, quitado = true)

    fun volverAPonerAutomatico(itemId: String) = cambiarAutomatico(itemId, quitado = false)

    /** Sin permiso, motivo ni PIN: sólo cambia si se usa el que ya traía el renglón. */
    private fun cambiarAutomatico(itemId: String, quitado: Boolean) {
        if (candado.rechaza("cambiar el descuento del renglón")) return
        _cartState.update { venta -> venta.copy(items = venta.items.map { if (it.id == itemId) it.copy(automaticoQuitado = quitado) else it }) }
    }

    fun removeItem(itemId: String) {
        if (candado.rechaza("quitar un renglón")) return
        quitarRenglones { items -> items.filterNot { it.id == itemId } }
    }

    /** Quitar el último renglón es «Limpiar carrito»: ni el tipo, ni el descuento, ni la llave pasan a la venta del cliente que sigue. */
    private fun quitarRenglones(cambio: (List<CartItem>) -> List<CartItem>) {
        if (cambio(_cartState.value.items).isEmpty()) return reiniciarCarrito()
        _cartState.update { it.copy(items = cambio(it.items)) }
    }

    fun incrementQuantity(itemId: String) {
        if (candado.rechaza("cambiar la cantidad")) return
        _cartState.update { current ->
            current.copy(
                items = current.items.map {
                    if (it.id == itemId) it.copy(quantity = it.quantity + 1) else it
                },
            )
        }
    }

    fun decrementQuantity(itemId: String) {
        if (candado.rechaza("cambiar la cantidad")) return
        quitarRenglones { items ->
            items.mapNotNull {
                when {
                    it.id != itemId -> it
                    it.quantity > 1 -> it.copy(quantity = it.quantity - 1)
                    else -> null // remove when reaching zero
                }
            }
        }
    }

    fun setItemNote(itemId: String, note: String?) {
        if (candado.rechaza("cambiar la nota del renglón")) return
        _cartState.update { current ->
            current.copy(
                items = current.items.map {
                    if (it.id == itemId) it.copy(itemNote = note?.takeIf { n -> n.isNotBlank() }) else it
                },
            )
        }
    }

    fun setOrderNote(note: String?) {
        if (candado.rechaza("cambiar la nota de la cuenta")) return
        _cartState.update { it.copy(orderNote = note?.takeIf { n -> n.isNotBlank() }) }
    }

    /** hz:0dc01bdd:D3 · ¿Este negocio elige cómo se entrega la venta? En los giros sin comida sobra (la misma regla que el POS). */
    val ofreceTipoDePedido: Boolean get() = !giroSinComida(secureStorage.getVenueType())

    fun setOrderType(tipo: OrderType) {
        if (candado.rechaza("cambiar el tipo de pedido")) return
        _cartState.update { it.copy(orderType = tipo) }
    }

    fun applyOrderDiscount(discount: Discount?) {
        if (candado.rechaza("cambiar el descuento")) return
        if (discount != null) soltarDescuentosEnCamino()
        val quitaElDelCliente = discount == null && _cartState.value.descuentoEsDelCliente
        if (quitaElDelCliente) elDelClienteEnCamino?.cancel()
        _cartState.update {
            it.copy(
                orderDiscount = discount,
                descuentoEsDelCliente = false,
                // «Quitar descuento» de los atajos también quita el del cliente: cuenta como su «Quitar».
                descuentosDelClienteQuitados = if (discount == null && it.descuentoEsDelCliente) {
                    it.descuentosDelClienteQuitados + listOfNotNull(_selectedCustomer.value?.id)
                } else {
                    it.descuentosDelClienteQuitados
                },
            )
        }
        // Como el botón «Quitar»: su aviso (y «Pedir autorización») se va con él (Codex r8 #4).
        if (quitaElDelCliente) _avisoDescuentoDelCliente.value = null
    }

    // ─────────────────────────────────────────────────────────────────────
    // Shortcuts actions: cortesía, manual discount, coupon, void
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Toggles cortesía on a single cart line. Cortesía wipes the line price
     * to $0 (see `CartItem.totalPriceCents`) and writes `isCortesia=true`
     * plus a required `reason` for the backend audit trail.
     *
     * Trying to mark an item that already has `itemDiscountId` set raises an
     * IllegalArgumentException from CartItem.init — backend rejects the
     * combination too. UI must guard so the operator can't even attempt it.
     */
    fun applyCortesiaToItem(itemId: String, reason: String) {
        if (candado.rechaza("dar una cortesía")) return
        val trimmed = reason.trim()
        require(trimmed.isNotEmpty()) { "Cortesía reason cannot be blank" }
        _cartState.update { current ->
            current.copy(
                items = current.items.map { item ->
                    if (item.id == itemId) {
                        item.copy(
                            isCortesia = true,
                            cortesiaReason = trimmed,
                            itemDiscountId = null,
                        )
                    } else item
                },
            )
        }
    }

    /** Reverts a cortesía back to a billable item. Keeps everything else intact. */
    fun removeCortesiaFromItem(itemId: String) {
        if (candado.rechaza("quitar una cortesía")) return
        _cartState.update { current ->
            current.copy(
                items = current.items.map { item ->
                    if (item.id == itemId) {
                        item.copy(isCortesia = false, cortesiaReason = null)
                    } else item
                },
            )
        }
    }

    /**
     * Applies a manual (operator-typed) order-level discount. The amount is
     * stored locally on the cart; when the cart is submitted via
     * `createOrderWithItems`, it travels as `discount` (no `orderDiscountId`).
     * Backend accepts freeform manual discounts when no Discount entity is
     * referenced.
     *
     * @param amountCents Positive cents to deduct from the cart total. Must
     *   not exceed the post-item-discount subtotal (UI clamps the input).
     * @param reason Optional reason. Kept on the cart for receipt rendering
     *   in a future iteration; not currently sent to the backend (the
     *   endpoint stores it on OrderDiscount.compReason via the discount entity
     *   only — manual discounts skip that path).
     */
    fun applyManualOrderDiscount(amountCents: Int, reason: String?) {
        if (candado.rechaza("aplicar un descuento")) return
        soltarDescuentosEnCamino()
        applyManualOrderDiscountInternal(amountCents, percent = null, reason, source = null)
    }

    /** «Descuento › Porcentaje» (hz:717fda70:D1): se guarda el %, no los pesos de este momento; sigue a la venta si cambian los productos. */
    fun applyManualPercentDiscount(percent: Int, reason: String?) {
        if (candado.rechaza("aplicar un descuento")) return
        soltarDescuentosEnCamino()
        applyManualOrderDiscountInternal(amountCents = 0, percent, reason, source = null)
    }

    /** Internal hook used by both the manual subview and the referral flow. */
    private fun applyManualOrderDiscountInternal(
        amountCents: Int,
        percent: Int?,
        reason: String?,
        source: String?,
    ) {
        // 4d (hz:a3cf9914:D28): sin «Aplicar descuentos» se pone igual y, al cobrar, un gerente lo autoriza con su PIN, atado a esa
        // venta y a ese importe. El PIN necesita red: sin ella se dice aquí, antes de que la cajera lo cuente en la cuenta.
        if ((amountCents > 0 || percent != null) && (!_canApplyDiscount.value || permisosDe != sesionActual()) &&
            !connectionStateManager.hasInternet()
        ) {
            _aviso.value = TEXTO_DESCUENTO_SIN_RED
            return
        }
        require(amountCents >= 0) { "Manual discount must be non-negative" }
        _cartState.update { current ->
            current.copy(
                manualDiscountFixedCents = amountCents,
                manualDiscountPercent = percent,
                manualDiscountReason = reason?.trim()?.takeIf { it.isNotEmpty() },
                manualDiscountSource = source,
                // Manual + predefined are mutually exclusive — clear the
                // predefined discount so subtotals stay consistent.
                orderDiscount = null,
                descuentoEsDelCliente = false,
            )
        }
    }

    /** Clears any manual order discount currently applied. */
    fun clearManualOrderDiscount() {
        if (candado.rechaza("quitar el descuento")) return
        _cartState.update { it.sinDescuentoAMano() }
    }

    /**
     * Validates a coupon code against the backend (no order required — the
     * validation is venue-scoped). On success, the resolved coupon is
     * converted into a synthetic `Discount` and applied at order level so
     * the rest of the cart math + the `createOrderWithItems` request works
     * the same as for predefined discounts. Returns the validation outcome
     * so UI can show an inline error; si la soltaron antes de que contestara, [TEXTO_CUPON_DE_OTRA_VENTA] (ver [soltarDescuentosEnCamino]).
     */
    suspend fun validateAndApplyCoupon(code: String): Result<Unit> {
        if (candado.rechaza("validar un cupón")) return Result.failure(VentaEnPreparacionException())
        if (necesitaInternet()) return Result.failure(IllegalStateException(TEXTO_CUPON_SIN_RED_AL_VALIDAR))
        val trimmed = code.trim().uppercase()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Código requerido"))
        }
        val venueId = secureStorage.getVenueId()
            ?: return Result.failure(IllegalStateException("No venueId in secure storage"))
        // 4d: sin «Canjear cupones» el cupón se pone igual y un gerente lo autoriza con su PIN al cobrar (`crearOrdenEnLinea`).
        // Contra lo que vale la venta sin el descuento de cuenta: la misma base que el monto. Y con su cliente: sin él no se mira su límite.
        val cartTotal = _cartState.value.subtotalCents / 100.0
        soltarDescuentosEnCamino()
        return coroutineScope {
            val validacion = async { validarYPonerCupon(venueId, trimmed, cartTotal) }
            validacionDelCupon = validacion
            try {
                validacion.await()
            } catch (e: CancellationException) {
                ensureActive() // la pantalla del cupón se cerró: no hay a quién contestarle
                Result.failure(IllegalStateException(TEXTO_CUPON_DE_OTRA_VENTA))
            }
        }
    }

    private suspend fun validarYPonerCupon(venueId: String, trimmed: String, cartTotal: Double): Result<Unit> {
        val validacion = discountRepository.validateCoupon(venueId, trimmed, cartTotal, _selectedCustomer.value?.id)
        currentCoroutineContext().ensureActive() // si la soltaron, aquí termina aunque la respuesta haya llegado completa
        return validacion.fold(
            onSuccess = { coupon ->
                if (necesitaInternet()) {
                    Result.failure(IllegalStateException(TEXTO_CUPON_SIN_RED_AL_VALIDAR))
                } else if (!coupon.isValid) {
                    Result.failure(IllegalStateException(coupon.invalidReason ?: "Este cupón no es válido."))
                } else if (coupon.scope != null && coupon.scope != "ORDER") {
                    Result.failure(IllegalStateException("Este cupón sólo aplica a ciertos productos y todavía no se puede usar en caja."))
                } else if (candado.rechaza("aplicar el cupón")) {
                    // La respuesta llegó con la venta ya preparándose: aplicarlo ahora cambiaría un carrito que ya viajó.
                    Result.failure(VentaEnPreparacionException())
                } else {
                    // El código de la respuesta; un servidor anterior a D5 no lo manda y sirve el que se escribió.
                    val codigo = coupon.code.ifBlank { trimmed }
                    val asDiscount = Discount(
                        id = coupon.id,
                        // El mismo nombre que le pone el SERVIDOR a la fila de la orden: lo que ve la cajera es lo que sale en el reporte.
                        name = "${coupon.name} ($codigo)",
                        type = coupon.type,
                        value = coupon.value,
                        scope = com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope.ORDER,
                        conditions = null,
                        active = true,
                        requiresAuthorization = false,
                        maxDiscountAmount = coupon.maxDiscountAmount,
                        couponCode = codigo,
                    )
                    _cartState.update {
                        it.sinDescuentoAMano().copy(orderDiscount = asDiscount, descuentoEsDelCliente = false)
                    }
                    Result.success(Unit)
                }
            },
            onFailure = { Result.failure(it) },
        )
    }

    fun applyOrderTaxPercent(percent: Int?) {
        if (candado.rechaza("cambiar el impuesto")) return
        // New Cobrar V1 intentionally disables order tax. Backend rejects
        // taxAmount != 0 until payment math, receipts, and dashboard totals
        // are updated together. Keep this no-op so stale UI/previews cannot
        // accidentally create a taxable checkout request.
        if (percent != null) {
            Timber.w("🛒 Ignoring tax selection in new Cobrar V1")
        }
        _cartState.update { it.copy(orderTaxPercent = null) }
    }

    // Llave de idempotencia del intento de creación de orden EN CURSO (retry-safety).
    // Vive de un intento fallido a su reintento IDÉNTICO; se limpia al crear la
    // orden y al limpiar el carrito. Ver [llaveDelIntento].
    private var orderAttemptExternalId: String? = null
    private var orderAttemptFingerprint: String? = null

    /**
     * La llave con que ESTA venta quedó en el aparato. No siempre es la del intento: si el disco no aceptó la última escritura, ahí sigue la de
     * antes, y ésa es la que «vaciar» tiene que quitar (Codex código r2 #2).
     */
    private var llaveGuardada: String? = null

    /** Escribir y anotar la llave van juntos: un cobro de la tablet que tape la pantalla no puede quedar entre los dos (Codex código r3 #2). */
    private suspend fun guardarCarrito(venueId: String, llave: String, cart: CartState, cliente: Customer?): Boolean =
        withContext(NonCancellable) {
            ventaSinRed.guardarCarrito(venueId, llave, cart, cliente, anterior = llaveGuardada).also { if (it) llaveGuardada = llave }
        }

    /** El borrado del carrito a medias que lanzó el último «vaciar»: la siguiente venta lo espera antes de escribir el suyo. */
    private var borradoDelCarrito: Job? = null

    /** También quita al cliente: si no, la venta de la persona que sigue nace con el descuento de su grupo (hz:2eb4740a:D14). */
    fun clearCart() {
        if (candado.rechaza("vaciar el carrito")) return
        _selectedCustomer.value = null
        reiniciarCarrito()
    }

    private fun reiniciarCarrito() {
        _cartState.value = CartState()
        _avisoDescuentoDelCliente.value = null
        // Also reset the referral capture state — the cart is a per-order
        // surface so anything tied to it (referral code, validation) must
        // go too. We do this in two steps so the cart collector emits its
        // empty state before the referral StateFlow flips.
        soltarDescuentosEnCamino()
        olvidarReferido()
        val llave = llaveGuardada
        llaveGuardada = null
        // ActiveCartState is updated by the collector in init.
        // Venta nueva = llave nueva (la huella ya lo garantizaría; esto es higiene).
        olvidarLlave()
        // D1: al borrar el último producto el cliente sigue elegido, y lo que se agregue trae su descuento (o su aviso), como al elegirlo.
        // Sólo con red, como al elegirlo. Quien vacía o termina la venta lo quita antes de llegar aquí.
        if (_selectedCustomer.value?.descuentoDelCliente != null && connectionStateManager.hasInternet()) {
            viewModelScope.launch {
                candado.activo.first { !it }
                revisarDescuentoDelCliente()
            }
        }
        // El cajero vació (o la venta terminó): el carrito a medias del aparato ya no es una venta pendiente.
        secureStorage.getVenueId()?.let { venueId ->
            borradoDelCarrito = viewModelScope.launch { ventaSinRed.borrarCarrito(venueId, llave) }
        }
    }

    /**
     * La venta actual pudo llegar al servidor si su llave es la última que salió a la red en esta corrida (con o sin token) o la de un
     * carrito que volvió de disco (pudo salir antes de morir el proceso). Una marca de cada una, sólo en memoria: con la llave actual
     * en una de ellas, cancelar o negar el PIN no es «sin autorizar».
     */
    private var llaveMandada: String? = null
    private var llaveRecuperada: String? = null

    /**
     * 4d: el descuento de la cuenta que un gerente autoriza con su PIN al cobrar si la sesión no tiene su permiso: el escrito a mano
     * (`discounts:apply`) o el cupón (`coupons:redeem`). La etiqueta y los centavos van en la llave del PIN, como el D21 del POS.
     */
    private data class DescuentoConPin(val permiso: String, val etiqueta: String, val centavos: Int)

    private fun descuentoAutorizable(c: CartState): DescuentoConPin? = when {
        c.orderDiscount == null && c.manualDiscountCents > 0 -> DescuentoConPin("discounts:apply", "manual", c.manualDiscountCents)
        c.couponCode != null -> DescuentoConPin("coupons:redeem", "cupon", c.discountCents)
        else -> null
    }

    /** 4d: el PIN del descuento de la última llave que salió sin respuesta; sólo en memoria (tras reiniciar se pide otro). */
    private data class PinDelDescuento(val llave: String, val descuento: DescuentoConPin, val token: String)
    private var pinGuardadoDelDescuento: PinDelDescuento? = null

    private fun olvidarLlave() {
        llaveMandada = null
        llaveRecuperada = null
        orderAttemptExternalId = null
        orderAttemptFingerprint = null
        pinGuardadoDelDescuento = null
    }

    fun selectStaff(staffId: String, staffName: String) {
        if (candado.rechaza("cambiar quién vende")) return
        _cartState.update {
            it.copy(selectedStaffId = staffId, selectedStaffName = staffName)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Customer selection (used by the cart panel header)
    // ─────────────────────────────────────────────────────────────────────

    fun selectCustomer(customer: Customer?) {
        // El cliente viaja en la orden (y cambiarlo limpia el referido, que es un descuento del carrito).
        if (candado.rechaza("cambiar el cliente") || necesitaInternet()) return
        val previous = _selectedCustomer.value
        _selectedCustomer.value = customer
        val otroCliente = previous?.id != customer?.id
        // Switching customer invalidates any cached referral validation
        // (the discount was computed for the previous customer's order).
        if (otroCliente) {
            soltarDescuentosEnCamino()
            clearReferral()
        }
        // D1: el descuento y la autorización eran de ESE cliente y de ESE descuento (si el negocio le cambió el suyo, se decide de
        // nuevo: la autorización del PIN no vale para otro descuento); un descuento que puso la cajera se queda.
        if (otroCliente || previous?.descuentoDelCliente?.discountId != customer?.descuentoDelCliente?.discountId) {
            elDelClienteEnCamino?.cancel()
            _cartState.update { c ->
                c.copy(
                    orderDiscount = c.orderDiscount.takeUnless { c.descuentoEsDelCliente },
                    descuentoEsDelCliente = false,
                    autorizacionDelDescuento = null,
                )
            }
        }
        // hz:2eb4740a:D14: sólo si cambió el GRUPO; con otra persona del mismo, nada se mueve. Antes que el suyo, que va sobre lo que quede.
        val grupoId = customer?.customerGroup?.id
        if (previous?.customerGroup?.id != grupoId) {
            _cartState.update { c -> c.copy(items = c.items.map { it.alCambiarDeCliente(ponAutomaticos, grupoId) }) }
        }
        viewModelScope.launch { revisarDescuentoDelCliente() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Referral capture (Plan 5A)
    // ─────────────────────────────────────────────────────────────────────

    /** Constant tag for the manual discount when sourced from a referral. */
    private val REFERRAL_DISCOUNT_SOURCE = "REFERRAL_NEW_CUSTOMER"

    fun onReferralCodeChange(code: String) {
        if (candado.rechaza("cambiar el código de referido") || necesitaInternet()) return
        _referralCode.value = code
        // Reset validation if the operator edits the code after a previous
        // validation result. Forces them to re-validate.
        if (_referralValidation.value !is ReferralCaptureUiState.Idle &&
            _referralValidation.value !is ReferralCaptureUiState.Validating
        ) {
            _referralValidation.value = ReferralCaptureUiState.Idle
            clearReferralDiscountOnly()
        }
    }

    /**
     * Validates the typed code against the backend. Requires a selected
     * customer; without one, the UI shows a hint and never calls this.
     *
     * When the validation succeeds, the discount is applied to the cart
     * immediately so the totals update in real time before the operator
     * confirms the charge.
     */
    fun validateReferralCode() {
        if (necesitaInternet()) return
        val venueId = secureStorage.getVenueId() ?: run {
            Timber.w("🎁 validateReferralCode skipped: no venueId")
            return
        }
        val customer = _selectedCustomer.value ?: run {
            Timber.w("🎁 validateReferralCode skipped: no customer selected")
            return
        }
        val code = _referralCode.value.trim()
        if (code.isEmpty()) return
        if (candado.rechaza("validar el referido")) return

        soltarDescuentosEnCamino()
        validacionDelReferido = viewModelScope.launch {
            _referralValidation.value = ReferralCaptureUiState.Validating
            val validacion = validateReferralUseCase(
                venueId = venueId,
                referralCode = code,
                newCustomerId = customer.id,
            )
            // Si la soltaron (otra venta, otro cliente), aquí termina, aunque el repositorio haya vuelto la cancelación un fallo.
            ensureActive()
            if (candado.rechaza("aplicar el referido") || necesitaInternet()) {
                // La respuesta llegó con la venta ya preparándose: su descuento no viajó. Se descarta y el cajero vuelve a validar.
                _referralValidation.value = ReferralCaptureUiState.Idle
                return@launch
            }
            validacion.fold(
                onSuccess = { result ->
                    when (result) {
                        is ReferralValidationResult.Valid -> {
                            _referralValidation.value = ReferralCaptureUiState.Valid(
                                referrerName = result.referrerName,
                                discountPercent = result.discountPercent,
                            )
                            // Aunque el programa no dé descuento: quien recomendó cuenta igual.
                            _cartState.update {
                                it.copy(referido = ReferidoDeLaVenta(code.uppercase(), result.referrerName, result.discountPercent))
                            }
                            applyReferralDiscount(result.discountPercent, result.referrerName)
                        }
                        is ReferralValidationResult.Invalid -> {
                            _referralValidation.value = ReferralCaptureUiState.Invalid(result.reason)
                            clearReferralDiscountOnly()
                        }
                    }
                },
                onFailure = { e ->
                    Timber.e(e, "🎁 Referral validate request failed")
                    _referralValidation.value = ReferralCaptureUiState.Invalid(
                        ReferralValidationResult.Reason.UNKNOWN,
                    )
                    clearReferralDiscountOnly()
                },
            )
        }
    }

    /** Resets referral state and any discount it applied. */
    fun clearReferral() {
        if (candado.rechaza("quitar el referido") || necesitaInternet()) return
        olvidarReferido()
        clearReferralDiscountOnly()
    }

    /** Quita el referido de la venta, y su descuento sólo si salió de él. */
    private fun clearReferralDiscountOnly() {
        _cartState.update { current ->
            if (current.manualDiscountSource == REFERRAL_DISCOUNT_SOURCE) {
                current.sinDescuentoAMano().copy(referido = null)
            } else {
                current.copy(referido = null)
            }
        }
    }

    /**
     * Applies the referral percent discount as a manual order-level discount
     * tagged with [REFERRAL_DISCOUNT_SOURCE]. Se guarda el %, así que sigue a la
     * venta como «Descuento › Porcentaje» (hz:717fda70:D1).
     */
    private fun applyReferralDiscount(discountPercent: Int, referrerName: String) {
        val pct = discountPercent.coerceIn(0, 100)
        if (pct == 0) return
        applyManualOrderDiscountInternal(
            amountCents = 0,
            percent = pct,
            reason = "Referido por $referrerName ($pct%)",
            source = REFERRAL_DISCOUNT_SOURCE,
        )
    }

    fun updateCustomerSearchQuery(query: String) {
        _customerSearchQuery.value = query
        searchCustomers(query)
    }

    fun reintentarBusquedaDeClientes() = searchCustomers(_customerSearchQuery.value)

    fun clearCustomerSearch() {
        customerSearchJob?.cancel()
        _isSearchingCustomers.value = false
        _falloBusquedaDeClientes.value = null
        _customerSearchQuery.value = ""
        _customerResults.value = emptyList()
    }

    /**
     * Fires off a search against [CustomerRepository.searchCustomers]. The repo
     * requires at least 2 characters for a general query; below that we
     * fall back to recent customers so the sheet always shows something useful
     * when it opens. Cancels any in-flight search on each call.
     */
    private var customerSearchJob: kotlinx.coroutines.Job? = null
    private fun searchCustomers(query: String) {
        if (necesitaInternet()) {
            _falloBusquedaDeClientes.value = NO_SE_PUDO_BUSCAR_CLIENTE
            return
        }
        val venueId = secureStorage.getVenueId() ?: return
        customerSearchJob?.cancel()
        _falloBusquedaDeClientes.value = null
        customerSearchJob = viewModelScope.launch {
            _isSearchingCustomers.value = true
            val trimmed = query.trim()
            val result = if (trimmed.length < 2) {
                customerRepository.getRecentCustomers(venueId)
            } else {
                customerRepository.searchCustomers(venueId, trimmed)
            }
            currentCoroutineContext().ensureActive() // otra búsqueda la reemplazó, o se cerró la hoja
            result.fold(
                onSuccess = {
                    val hayRed = connectionStateManager.hasInternet()
                    _customerResults.value = if (hayRed) it else emptyList()
                    if (!hayRed) _falloBusquedaDeClientes.value = NO_SE_PUDO_BUSCAR_CLIENTE
                },
                onFailure = { e ->
                    Timber.e(e, "🛒 Customer search failed")
                    _customerResults.value = emptyList()
                    _falloBusquedaDeClientes.value = porQueNoSeBusco(e)
                },
            )
            _isSearchingCustomers.value = false
        }
    }

    /**
     * Eagerly load recent customers so the sheet has content when it opens.
     * Called by the UI when the sheet appears.
     */
    fun loadRecentCustomers() {
        if (_customerResults.value.isEmpty() && _customerSearchQuery.value.isBlank()) {
            searchCustomers("")
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Search and product cache
    // ─────────────────────────────────────────────────────────────────────

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    private var refreshJob: Job? = null
    private var refreshVenueId: String? = null
    private var contextoDelCatalogo: Pair<String?, String?>? = null
    private var versionDelCatalogo = 0
    private var generacionDelContexto = 0

    companion object {
        /**
         * Dónde se lee y se mapea el catálogo guardado (Gson de extras y variantes): fuera del hilo principal, como Órdenes. Vive en el
         * companion porque el primer refresco sale del `init`; las pruebas lo ponen en `Dispatchers.Unconfined` en `@Before`.
         */
        internal var despachadorDelCatalogo: CoroutineDispatcher = Dispatchers.Default

        /** D1: el permiso del descuento del cliente; el mismo nombre en la sesión y en el PIN del gerente. */
        private const val PERMISO_DESCUENTO = "discounts:apply"
    }

    /**
     * Catálogo guardado primero, luego la red (como `MenuViewModel.performProductsRefresh`). Pinta lo guardado del negocio ACTUAL
     * (Room filtra por `venue_id`) aunque venga vacío: tras cambiar de negocio nunca se queda pintado el anterior. Con red lo
     * refresca [CatalogoGuardado] (que también lo guarda); sin red no se pregunta, y si la red falla lo pintado se queda. Mientras
     * lee y pregunta, [isLoading] gira (el botón de refrescar; la cuadrícula sólo tapa la pantalla si no hay nada pintado).
     * Seguro de llamar varias veces: con el mismo negocio refrescando no lo reinicia; con otro negocio cancela el anterior.
     */
    fun refreshProducts() {
        if (contextoDelCatalogo != sesionActual()) actualizarEstadoDeCobrar()
        val contexto = sesionActual()
        val venueId = contexto.first ?: return
        if (refreshJob?.isActive == true && refreshVenueId == venueId) return
        refreshJob?.cancel()
        refreshVenueId = venueId
        val version = ++versionDelCatalogo
        refreshJob = viewModelScope.launch {
            _isLoading.value = true
            try {
                try {
                    val (guardados, categoriasGuardadas) = withContext(despachadorDelCatalogo) {
                        productDao.getAllProducts(venueId).toDomain() to productCategoryDao.getAllCategories(venueId).toCategoryDomain()
                    }
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto) return@launch
                    _products.value = guardados
                    _categories.value = categoriasGuardadas
                    _errorCatalogo.value = null
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto || versionDelCatalogo != version) return@launch
                    Timber.e(e, "🛒 No se pudo leer el catálogo guardado")
                    _errorCatalogo.value = "No se pudo leer el catálogo guardado. Se conserva lo anterior; vuelve a intentar."
                    _aviso.value = _errorCatalogo.value
                }
                if (!connectionStateManager.hasInternet()) return@launch
                var productosRecuperados = false
                try {
                    val list = catalogoGuardado.refrescar(venueId).getOrThrow()
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto) return@launch
                    _products.value = list
                    productosRecuperados = true
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto || versionDelCatalogo != version) return@launch
                    Timber.w(e, "🛒 Failed to refresh products (se queda el catálogo guardado)")
                    if (_products.value.isEmpty() && _errorCatalogo.value == null) {
                        _errorCatalogo.value = "No se pudo actualizar el catálogo. Se conserva lo guardado; vuelve a intentar."
                    }
                }
                try {
                    val list = productRepository.getCategories(venueId).getOrThrow()
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto) return@launch
                    productCategoryDao.upsertCategories(list.toCategoryEntities(venueId, System.currentTimeMillis()))
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto) return@launch
                    _categories.value = list
                    if (productosRecuperados) {
                        if (_aviso.value == _errorCatalogo.value) _aviso.value = null
                        _errorCatalogo.value = null
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto || versionDelCatalogo != version) return@launch
                    Timber.w(e, "🛒 Failed to refresh categories (se quedan las guardadas)")
                }
            } finally {
                // Una lectura cancelada no apaga el giro de la que la reemplazó.
                if (versionDelCatalogo == version) _isLoading.value = false
            }
        }
    }

    /**
     * La variante `id` tal como está en el catálogo de AHORA, o `null` si ya no está. La hoja de variantes entrega la copia con la que se
     * abrió; antes de actuar se vuelve a leer aquí, para que un refresco con la hoja abierta (extras nuevos, talla agotada) cuente.
     * A diferencia de Órdenes, una talla agotada SÍ se devuelve: Cobro rápido la muestra y al elegirla avisa que no está disponible.
     */
    fun productoVigente(id: String): Product? = _products.value.firstOrNull { it.id == id && it.categoryIsActive }

    /**
     * Busca un código escaneado. Con red pregunta al servidor (el producto trae `catalogAt` de la raíz de la respuesta); sin red, o si
     * la red falla, lo busca por SKU o GTIN en el catálogo guardado del negocio actual (con su `catalog_at` guardado).
     * [onResult] recibe el producto (o `null`) y si se buscó en el catálogo guardado: así la pantalla no dice «no encontrado» cuando
     * sólo miró lo guardado. Un fallo de lectura publica un aviso y no llama a [onResult]; una cancelación se propaga.
     */
    fun findProductByBarcode(barcode: String, onResult: (producto: Product?, delCatalogoGuardado: Boolean) -> Unit) {
        val contexto = sesionActual()
        val venueId = contexto.first ?: return
        val generacion = generacionDelContexto
        viewModelScope.launch {
            if (connectionStateManager.hasInternet()) {
                try {
                    val producto = productRepository.getProductByBarcode(venueId, barcode).getOrThrow()
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() == contexto && generacionDelContexto == generacion) onResult(producto, false)
                    return@launch
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    currentCoroutineContext().ensureActive()
                    if (sesionActual() != contexto || generacionDelContexto != generacion) return@launch
                    Timber.w(e, "🛒 Barcode lookup failed; se busca en el catálogo guardado")
                }
            }
            try {
                val guardado = withContext(despachadorDelCatalogo) { productDao.getProductByCodigo(venueId, barcode)?.toDomain() }
                currentCoroutineContext().ensureActive()
                if (sesionActual() == contexto && generacionDelContexto == generacion) onResult(guardado, true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                currentCoroutineContext().ensureActive()
                if (sesionActual() != contexto || generacionDelContexto != generacion) return@launch
                Timber.e(e, "🛒 Barcode lookup in saved catalog failed")
                _aviso.value = "No se pudo leer el catálogo guardado para buscar el código. Vuelve a escanear."
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Saved carts (set aside / resume)
    // ─────────────────────────────────────────────────────────────────────

    /** Persists the current cart for later resumption. Returns true if saved. */
    suspend fun saveCurrentCart(name: String? = null): Boolean {
        val current = _cartState.value
        if (current.isEmpty) return false
        val snapshot = SavedCart(
            id = UUID.randomUUID().toString(),
            name = name?.takeIf { it.isNotBlank() }
                ?: "Carrito ${current.itemCount} producto${if (current.itemCount == 1) "" else "s"}",
            items = current.items.map { it.toSavedCartItem() },
            orderDiscount = current.orderDiscount?.toSaved(),
            manualDiscountCents = current.manualDiscountCents,
            manualDiscountReason = current.manualDiscountReason,
            orderNote = current.orderNote,
            orderTaxPercent = current.orderTaxPercent,
        )
        savedCartsRepository.save(snapshot)
        return true
    }

    suspend fun deleteSavedCart(id: String) = savedCartsRepository.delete(id)

    // ─────────────────────────────────────────────────────────────────────
    // Shortcuts (Mosaico) — venue-scoped, persisted in Room
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Assign or reassign a shortcut at [position]. If a shortcut already exists
     * at that position for the current venue, it is replaced (the unique index
     * on `(venue_id, position)` enforces this at the DB level).
     */
    fun assignShortcut(product: Product, position: Int) {
        val venueId = secureStorage.getVenueId() ?: run {
            Timber.w("🛒 assignShortcut skipped: no venueId")
            return
        }
        viewModelScope.launch {
            // Query the repo directly instead of `shortcuts.value`. The cached
            // StateFlow uses `SharingStarted.Lazily` so its value may be stale
            // when the UI isn't actively collecting (e.g. during the brief
            // window the user is on the Configurar tab without having opened
            // the Shortcuts tab first).
            val existing = mosaicRepository.get(venueId).firstOrNull { it.position == position }
            mosaicRepository.upsert(
                MosaicShortcut(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    venueId = venueId,
                    productId = product.id,
                    position = position,
                    label = product.name,
                    colorHex = product.categoryColor,
                ),
            )
        }
    }

    fun removeShortcut(id: String) {
        viewModelScope.launch { mosaicRepository.delete(id) }
    }

    /**
     * Toque de un atajo: busca el producto en el catálogo pintado (guardado o de la red) y lo agrega. Si tiene algún grupo de extras
     * OBLIGATORIO no lo agrega: lo devuelve para que la pantalla abra la misma hoja de extras que la cuadrícula (sin sus obligatorios
     * se vendería incompleto). `null` = ya se agregó, o el producto ya no está en el catálogo.
     */
    fun addShortcutToCart(shortcut: MosaicShortcut): Product? {
        // Tampoco abre la hoja de extras: lo que entrara ahí saldría fuera de la venta que se está preparando.
        if (candado.rechaza("agregar un atajo")) return null
        val product = _products.value.firstOrNull { it.id == shortcut.productId } ?: run {
            Timber.w("🛒 Shortcut ${shortcut.id} references missing product ${shortcut.productId}")
            return null
        }
        if (!product.categoryIsActive) {
            _aviso.value = avisoDeCategoriaDesactivada(product)
            return null
        }
        if (product.modifierGroups.any { it.effectiveMinSelections > 0 }) return product
        addProduct(product)
        return null
    }

    // ─────────────────────────────────────────────────────────────────────
    // Payment / order handoff (Phase 5)
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Inspects the current cart and produces the payload the navigation layer
     * needs to open `PaymentScreen`.
     *
     * Routing ([caminoDelCobro], D3 del spec «Cobrar sin red»):
     * - Sólo importes con red y sin cliente → [PaymentNavigationPayload.Fast] (no order is created, mirrors today's "Pago Rápido" flow exactly).
     * - Con productos y red → la orden completa en `/orders/with-items`, como hoy. La llave (`externalId`) y el carrito quedan en el
     *   aparato ANTES del POST ([VentaSinRedRepository.guardarCarrito]); si no se pudieron escribir, no se sale a la red.
     *   Si el servidor no contesta ([pasaALaVentaLocal]) ⇒ venta local con la MISMA llave; otro error (4xx) ⇒ como hoy.
     * - Sin red (o sólo importes en $0) → venta local: [PaymentNavigationPayload.VentaLocal] (sólo efectivo) o, en $0, la fila ya
     *   guardada sin abrir la pantalla de cobro ([PaymentNavigationPayload.VentaEnCeroGuardada]).
     *
     * Mientras corre, el carrito no cambia ([ventaEnPreparacion]).
     */
    suspend fun prepareForPayment(): Result<PaymentNavigationPayload> = candado.mientras {
        soltarDescuentosEnCamino() // esta venta viaja sin él; el código escrito se queda por si la cajera regresa
        prepararCobro()
    }

    private suspend fun prepararCobro(): Result<PaymentNavigationPayload> {
        val current = _cartState.value
        errorParaCobrar(current)?.let { return Result.failure(IllegalStateException(it)) }
        if (current.isEmpty) {
            return Result.failure(IllegalStateException("Cart is empty"))
        }
        if (current.taxCents != 0) {
            return Result.failure(IllegalStateException("El impuesto no está disponible en Cobrar V1"))
        }
        // Un «vaciar» de hace un instante termina de borrar el carrito a medias antes de que esta venta escriba el suyo.
        borradoDelCarrito?.join()

        val amountPesos = (current.totalCents / 100.0).toString()
        // 📴 Lo que lleva orden necesita al SERVIDOR: con la franja de «sin servidor» crear la orden esperaba ~25 s y luego caía a la
        // venta local con la misma llave. Ahora va directo, como sin internet (encargo 97042c). Sólo importes sigue mirando internet:
        // su cobro rápido no espera al servidor (efectivo a la cola al instante) y la tarjeta puede no necesitarlo (Codex r1 #5).
        val hayServidor = connectionStateManager.isFullyConnected()
        // 🔴 D5: el cupón necesita al SERVIDOR: sin red no se guarda como venta local (se subiría como un descuento libre), se dice. Y un
        // cobro rápido no tiene orden donde ligarlo: con cupón siempre hay orden, aunque sean puros importes. Igual con el descuento del
        // cliente (D1): se registra como lo que es, en su orden. Y con un referido (hz:0dc01bdd:D17), que sólo cuenta si su venta se paga, o
        // un cliente (hz:20bf198f:D7): el cobro rápido no lo lleva y perdía sus puntos y su historial. En $0 no hace falta: se guarda en la
        // terminal con su cliente. Un puesto que cobra pero no crea ventas sigue con el cobro rápido, sin registrarlos (Codex r1 #1).
        if (current.couponCode != null && !hayServidor) return Result.failure(IllegalStateException(TEXTO_CUPON_SIN_RED))
        // 4d (ajuste 3): con el PIN del gerente, también «Sólo importes» crea primero la venta autorizada y luego cobra.
        val pinDelDescuento = descuentoAManoSinPermiso(current)
        val clienteQuePaga = _selectedCustomer.value != null && current.totalCents > 0
        val llevaOrden = current.hasProductItems || current.couponCode != null || current.descuentoEsDelCliente ||
            pinDelDescuento || ((current.referido != null || clienteQuePaga) && puedeCrearVentas())
        val hayRed = if (llevaOrden) hayServidor else connectionStateManager.hasInternet()
        return when (caminoDelCobro(llevaOrden, current.totalCents, hayRed)) {
            CaminoDelCobro.RAPIDO -> {
                // Sin orden y sin carrito durable (como hoy). Un carrito a medias de un intento anterior ya no es esta venta.
                secureStorage.getVenueId()?.let { ventaSinRed.borrarCarrito(it, llaveGuardada) }
                Result.success(PaymentNavigationPayload.Fast(amountPesos))
            }
            CaminoDelCobro.EN_LINEA -> cobrarEnLinea(current, amountPesos)
            CaminoDelCobro.LOCAL -> {
                // 4d: una venta local se reproduce sin el PIN: el descuento sin permiso se quedaría sin autorizar con el dinero cobrado.
                if (pinDelDescuento) return Result.failure(IllegalStateException(TEXTO_DESCUENTO_SIN_RED))
                // Una venta local se reproduce por /mobile SIN token: una cortesía sin permiso la rechazaría el servidor. El PIN necesita red.
                if (llevaCortesia(current) && !permissionsRepository.hasPermission("orders:comp")) {
                    return Result.failure(IllegalStateException(
                        (if (hayRed) "" else "Sin conexión: ") + "el PIN del gerente necesita internet. Quita la cortesía o cobra cuando vuelva la red",
                    ))
                }
                ventaLocal(current, amountPesos, llaveYaUsada = null)
            }
        }
    }

    /**
     * hz:20bf198f:D7: si la última lista de esta sesión dice que sí, basta (el SERVIDOR lo vuelve a exigir al crear la cuenta): preguntarle
     * aquí, con el SERVIDOR colgado, sumaba ~25 s de «Preparando…» (medido en la PAX). Si dice que no, se pregunta aunque sea reciente: se lo
     * pudieron dar hace un minuto y el cliente se perdía (Codex r2 #1).
     */
    private suspend fun puedeCrearVentas(): Boolean = "orders:create" in permissionsRepository.ultimaListaGuardada().orEmpty() ||
        "orders:create" in permissionsRepository.getPermissions(forceRefresh = true).getOrNull().orEmpty()

    private suspend fun cobrarEnLinea(current: CartState, amountPesos: String): Result<PaymentNavigationPayload> {
        val venueId = secureStorage.getVenueId()
            ?: return Result.failure(IllegalStateException("No venueId in secure storage"))
        val staffId = staffDe(current) ?: return Result.failure(IllegalStateException("No staffId in secure storage"))
        val cliente = _selectedCustomer.value
        val pedido = pedidoEnLinea(current, staffId, cliente?.id)
        val llave = llaveDelIntento(pedido)
        // ANTES del POST: si el proceso muere esperando la respuesta, al reabrir Cobrar vuelve este carrito con ESTA llave y el reintento
        // encuentra la misma orden por `externalId`. Si no quedó escrito, no se sale a la red.
        if (!guardarCarrito(venueId, llave, current, cliente)) {
            return Result.failure(IllegalStateException(TEXTO_NO_SE_GUARDO_LA_VENTA))
        }
        val creada = crearOrdenEnLinea(venueId, pedido, llave, pagarDespues = null)
        val fallo = creada.exceptionOrNull()
        if (fallo != null) {
            if (!pasaALaVentaLocal(fallo)) return Result.failure(fallo) // 4xx, 500…: como hoy (el carrito y su llave se quedan)
            // D5: el carrito y su llave se quedan: si la creación sí llegó, el reintento encuentra la misma orden.
            if (current.couponCode != null) return Result.failure(IllegalStateException(TEXTO_CUPON_SIN_RED))
            Timber.w(fallo, "🛒 El servidor no contestó al crear la orden: sigue como venta local con la misma llave")
            return ventaLocal(current, amountPesos, llaveYaUsada = llave)
        }
        val order = creada.getOrThrow()
        loYaPagado(order, llave)?.let { return Result.failure(IllegalStateException(it)) }
        // La venta en línea terminó de prepararse: la orden ya existe y el cobro sigue en la pantalla de pago.
        ventaSinRed.borrarCarrito(venueId, llave)
        // D5 (Codex r1 #7): con cupón manda el total del SERVIDOR, que acepta un centavo de redondeo: ése se cobra, y sólo es cortesía si
        // allá quedó en $0 (si no, la cuenta se quedaba debiendo $0.01 con la pantalla diciendo «completada»).
        // hz:5fad4f26:D14: sin cupón pasa lo mismo (descuento del cliente que el dueño cambió con el carrito abierto, descuento libre,
        // precio): la terminal cobraba $134.99 de una orden de $135.00. Ahí manda lo que la orden debe (`remainingBalance`) sólo si está a
        // un centavo de la pantalla y no es un $0 que la pantalla no ve; en cualquier otro caso, lo de la pantalla, como antes (Codex D14
        // r2: un saldo lejano sólo sale de un reintento sobre una orden que otro cambió, y ahí no se adivina). La pantalla de pago ya
        // enseña este importe antes de cobrar.
        val totalDelServidor = when {
            order.paidAmount.signum() > 0 -> order.remainingBalance // ya se le dijo a la cajera ([loYaPagado])
            current.couponCode != null -> order.total
            else -> totalDelServidorParaCobrar(order.remainingBalance, current.totalCents)
        }
        val gratis = totalDelServidor?.let { it.signum() == 0 } ?: (current.totalCents == 0)
        val importe = totalDelServidor?.toPlainString() ?: amountPesos
        return Result.success(
            if (gratis) {
                PaymentNavigationPayload.CompletedFreeCart(
                    amountPesosString = importe,
                    orderId = order.id,
                    orderNumber = order.orderNumber,
                    esCortesia = !current.enCeroPorAutomatico,
                )
            } else {
                PaymentNavigationPayload.Order(
                    amountPesosString = importe,
                    orderId = order.id,
                    orderNumber = order.orderNumber,
                    wasPayLaterOrder = false,
                )
            },
        )
    }

    /** Lo que falta de una venta con abono, tal como se le dijo a la cajera: el segundo «Cobrar» cobra eso, y sólo si no cambió. */
    private var saldoAvisado: Pair<String, BigDecimal>? = null

    /** La venta que el SERVIDOR ya dijo que tiene dinero: sin red no puede seguir como venta local, que cobraría el total (auditoría r1, raro 1). */
    private var llaveConDinero: String? = null

    /**
     * hz:nube0000:na9d2cff (DINERO): el reintento encontró la venta por su llave y ya tenía dinero de otro aparato. Antes se pedía el total
     * del carrito, aunque ya estuviera pagada. `null` = se puede abrir el cobro; si no, lo que lee la cajera (el carrito y su llave se quedan).
     */
    private fun loYaPagado(order: Order, llave: String): String? {
        if (order.paidAmount.signum() <= 0) return null
        llaveConDinero = llave
        if (order.remainingBalance.signum() <= 0) return "Esta venta ya se cobró. Vacía el carrito para empezar otra."
        val saldo = order.id to order.remainingBalance
        if (saldoAvisado == saldo) return null
        saldoAvisado = saldo
        return "Esta venta ya tiene un abono: faltan ${ReportPaymentBlock.money(order.remainingBalance)}. Toca Cobrar otra vez para cobrar sólo eso."
    }

    /**
     * 💵 La venta local: el pedido para mobile (centavos, `isOfflineReplay`) y los renglones del ticket, con [llaveYaUsada] si ya
     * hubo un intento en línea (o la del carrito si no). En $0 se guarda YA como fila y no abre la pantalla de cobro; si no, el carrito a
     * medias se guarda antes de navegar con la venta (sólo efectivo) y la pantalla de cobro inserta la fila (C3).
     */
    private suspend fun ventaLocal(current: CartState, amountPesos: String, llaveYaUsada: String?): Result<PaymentNavigationPayload> {
        // D1 (diseño v5): el descuento del cliente nunca entra a una venta local. Ésta es la única puerta (sin red, y la caída de
        // `with-items` por red), como la cortesía sin red: se dice y la cajera lo quita o espera la red.
        if (current.descuentoEsDelCliente) {
            return Result.failure(IllegalStateException(textoDescuentoSinRed()))
        }
        val venueId = secureStorage.getVenueId()
            ?: return Result.failure(IllegalStateException("No venueId in secure storage"))
        val staffId = staffDe(current) ?: return Result.failure(IllegalStateException("No staffId in secure storage"))
        val cliente = _selectedCustomer.value
        val llave = llaveYaUsada ?: llaveDelIntento(pedidoEnLinea(current, staffId, cliente?.id))
        if (llave == llaveConDinero) return Result.failure(IllegalStateException(TEXTO_CON_DINERO_SIN_RED))
        if (!guardarCarrito(venueId, llave, current, cliente)) {
            return Result.failure(IllegalStateException(TEXTO_NO_SE_GUARDO_LA_VENTA))
        }
        val shiftId = try {
            ventaSinRed.turnoDeLaVenta(venueId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.e(e, "🛒 No se pudo leer la caja guardada para preparar la venta")
            return Result.failure(IllegalStateException("No se pudo leer la caja guardada. La venta se conserva; vuelve a intentar.", e))
        }
        val productos = _products.value.associateBy { it.id }
        val ahora = System.currentTimeMillis()
        val venta = VentaLocal(
            llave = llave,
            venueId = venueId,
            staffId = staffId,
            shiftId = shiftId,
            createdAtLocal = ahora,
            totalCents = current.totalCents,
            pedidoJson = armarPedidoParaMobile(current, llave, staffId, shiftId, ahora, productos, customerId = cliente?.id),
            renglones = renglonesDeTicket(current, llave, productos),
        )
        if (current.totalCents == 0) {
            return ventaSinRed.guardarVentaEnCero(venta).fold(
                onSuccess = {
                    // El carrito ya terminó: una recreación de la pantalla conserva SU ticket, nunca permite cobrarlo otra vez.
                    _ventaEnCeroGuardada.value = venta
                    _selectedCustomer.value = null // [venta] ya lleva el suyo
                    reiniciarCarrito()
                    Result.success(PaymentNavigationPayload.VentaEnCeroGuardada(amountPesos, venta))
                },
                onFailure = { e ->
                    Timber.e(e, "🛒 No se pudo guardar la venta en \$0")
                    Result.failure(if (e is VentaLocalYaGuardadaException) e else IllegalStateException(TEXTO_NO_SE_GUARDO_LA_VENTA, e))
                },
            )
        }
        return Result.success(PaymentNavigationPayload.VentaLocal(amountPesos, Gson().toJson(venta)))
    }

    /**
     * «Pagar después»: la venta queda como cuenta abierta a nombre del cliente elegido. Si sale bien, la venta se vacía aquí mismo y lo que lee
     * la cajera sale por [aviso] (también si volvió a la pantalla después).
     *
     * 🔒 hz:ec8ddb18:D3 (DINERO). Confirmada, ya no es un carrito que se pueda cambiar: pasa a [CuentasDelAparato] ANTES de salir a la red y,
     * si nadie contesta (o no hay servidor), se queda ahí, sube sola con su misma llave y la cajera sigue vendiendo. Antes volvía al
     * carrito, y cualquier cambio hacía una segunda cuenta. Sólo un «no» del SERVIDOR la regresa al carrito.
     *
     * Corre en el ViewModel: un cobro de la tablet que tape la pantalla no lo corta. Mientras, el carrito no cambia ([ventaEnPreparacion]).
     */
    suspend fun createPayLaterOrder(): Result<Unit> = viewModelScope.async(start = CoroutineStart.UNDISPATCHED) {
        candado.mientras {
            soltarDescuentosEnCamino()
            borradoDelCarrito?.join()
            val current = _cartState.value
            val cliente = _selectedCustomer.value
            val error = errorParaCobrar(current)
            when {
                error != null -> Result.failure(IllegalStateException(error))
                current.isEmpty -> Result.failure(IllegalStateException("El carrito está vacío"))
                cliente == null -> Result.failure(IllegalStateException("Selecciona un cliente para Pagar después"))
                current.totalCents == 0 -> Result.failure(
                    IllegalStateException("El total es \$0 — usa cortesía/cobrar normal en lugar de Pagar después"),
                )
                else -> dejarAPagarDespues(current, cliente)
            }
        }
    }.await()

    private suspend fun dejarAPagarDespues(current: CartState, cliente: Customer): Result<Unit> {
        val venueId = secureStorage.getVenueId() ?: return Result.failure(IllegalStateException("No venueId in secure storage"))
        val staffId = staffDe(current) ?: return Result.failure(IllegalStateException("No staffId in secure storage"))
        // Lo que la terminal no puede volver a mandar sola: sin servidor no se guarda (la cajera lo quita o espera).
        val pideInternet = when {
            current.couponCode != null -> TEXTO_CUPON_SIN_RED
            current.descuentoEsDelCliente -> textoDescuentoSinRed()
            descuentoAManoSinPermiso(current) -> TEXTO_DESCUENTO_SIN_RED
            llevaCortesia(current) && !permissionsRepository.hasPermission("orders:comp") ->
                "Sin conexión: el PIN del gerente necesita internet. Quita la cortesía o espera a que vuelva la red"
            else -> null
        }
        val hayServidor = connectionStateManager.isFullyConnected()
        if (!hayServidor && pideInternet != null) return Result.failure(IllegalStateException(pideInternet))
        val pedido = pedidoEnLinea(current, staffId, cliente.id)
        val llave = llaveDelIntento(pedido)
        // 4d (Codex r1 #4): antes del PIN y del POST, como en Cobrar.
        if (!guardarCarrito(venueId, llave, current, cliente)) {
            return Result.failure(IllegalStateException(TEXTO_NO_SE_GUARDO_LA_VENTA))
        }
        // A nombre de quien vendió, aunque suba con la sesión de otra persona.
        val cuenta = CuentaAMandar(current.copy(selectedStaffId = staffId), cliente, subeSola = pideInternet == null)
        otroImporte = null
        // La subida pudo tomarla de una lista vieja: la suelta en cuanto ve que la venta está en el carrito (Codex código r3 #5).
        while (!ventaSinRed.reservarCuenta(llave)) delay(50)
        val resultado = try {
            when {
                hayServidor -> crearOrdenEnLinea(venueId, pedido, llave, pagarDespues = cuenta)
                ventaSinRed.guardarCuenta(venueId, llave, cuenta.cart, cliente, subeSola = true) -> Result.failure(CuentaSinRespuesta(subeSola = true))
                else -> Result.failure(IllegalStateException(TEXTO_NO_SE_GUARDO_LA_VENTA))
            }
        } finally {
            ventaSinRed.soltarCuenta(llave)
        }
        val fallo = resultado.exceptionOrNull()
        if (fallo != null && fallo !is CuentaSinRespuesta) return Result.failure(fallo)
        if (fallo != null) PaymentSyncScheduler.anotarSubidaSinRespuesta() // al contestar el SERVIDOR, la terminal la sube
        _selectedCustomer.value = null
        reiniciarCarrito()
        _aviso.value = when ((fallo as? CuentaSinRespuesta)?.subeSola) {
            null -> listOfNotNull(
                "Cuenta ${OrderNumberFormatter.display(resultado.getOrThrow().orderNumber).orEmpty()} guardada como Pagar después",
                otroImporte,
            ).joinToString(". ")
            true -> "La cuenta de ${cliente.displayName} quedó guardada en la terminal. Se sube sola al volver la conexión."
            false -> "No sabemos si la cuenta de ${cliente.displayName} se guardó. La terminal lo revisa sola: mírala en «Cuentas por cobrar»."
        }
        return Result.success(Unit)
    }

    /** La venta que se manda como «Pagar después». [subeSola]: sin cupón, sin el descuento del cliente y sin PIN de nadie. */
    private data class CuentaAMandar(val cart: CartState, val cliente: Customer, val subeSola: Boolean)

    /** La cuenta de esta confirmación quedó por otro importe: un «Cobrar» de antes, con su misma llave, llegó tarde (Codex código r3 #4). */
    private var otroImporte: String? = null

    /** La cuenta se quedó en el aparato: no sabemos si el SERVIDOR la tiene. */
    private class CuentaSinRespuesta(val subeSola: Boolean) : Exception("La cuenta se quedó en la terminal")

    /**
     * Manda la cuenta con la venta ya guardada como tal. Un «no» del SERVIDOR la devuelve al carrito, con su llave; cualquier otra cosa, no: la
     * cuenta puede existir, y en el carrito un cambio haría otra. «No» es sólo lo que
     * [com.jaac.avoqado_tpv.core.data.network.interceptors.PruebaDeOrigenInterceptor] comprobó que contestó Avoqado (Codex código r1 #2), y
     * vale porque este envío sale UNA vez: nadie lo repite por su cuenta tras perderse la respuesta (r2 #1 y #4, `OrderRepositoryImpl`).
     */
    private suspend fun mandarCuenta(
        venueId: String,
        llave: String,
        cuenta: CuentaAMandar,
        subeSola: Boolean,
        mandar: suspend () -> Result<Order>,
    ): Result<Order> {
        if (!ventaSinRed.guardarCuenta(venueId, llave, cuenta.cart, cuenta.cliente, subeSola)) {
            return Result.failure(IllegalStateException(TEXTO_NO_SE_GUARDO_LA_VENTA))
        }
        // Ya está a salvo en el aparato: con el SERVIDOR mudo no tiene caso esperar los 25 s de «Cobrar». La que no puede subir sola, sí: preguntar
        // por su llave con el envío todavía en camino la cerraría.
        val resultado = (if (subeSola) withTimeoutOrNull(ESPERA_DE_PAGAR_DESPUES_MS) { mandar() } else mandar())
            ?: Result.failure(java.net.SocketTimeoutException("Sin respuesta a tiempo"))
        val fallo = resultado.exceptionOrNull()
        if (fallo == null) {
            otroImporte = ventaSinRed.confirmarCuenta(llave, resultado.getOrThrow().total)
            return resultado
        }
        val dijoQueNo = when (fallo) {
            is PermisoRequeridoException, is PreciosCambiaronException -> true
            is ApiException.HttpError -> fallo.code in PERMANENT_HTTP_CODES
            else -> false
        }
        // hz:2790c379:D3: con otro precio vuelve ya corregida, en la misma escritura: si se apaga aquí, no regresa con el de antes (r2 #3).
        val corregida = (fallo as? PreciosCambiaronException)?.let { cuenta.cart.conPreciosDeHoy(it.cambios) }
        if (dijoQueNo && ventaSinRed.cuentaAlCarrito(llave, corregida)) return resultado
        Timber.w(fallo, "🧾 «Pagar después» sin respuesta: la cuenta se queda en la terminal")
        return Result.failure(CuentaSinRespuesta(subeSola))
    }

    private fun staffDe(current: CartState): String? =
        current.selectedStaffId.takeIf { it.isNotBlank() } ?: secureStorage.getStaffId()

    /**
     * El cuerpo de `/tpv/.../orders/with-items` del carrito, SIN `externalId` ni la autorización del descuento (es también la huella de
     * la venta: un reintento con o sin el PIN del gerente conserva su llave). Las dos se ponen en [crearOrdenEnLinea].
     */
    private fun pedidoEnLinea(current: CartState, staffId: String, customerId: String?): TpvCreateOrderWithItemsRequest {
        val requestItems = current.items.map { item ->
            val productId = (item.type as? CartItemType.ProductItem)?.productId
            TpvCreateOrderWithItemsItem(
                productId = productId,
                name = if (productId == null) item.name else null,
                quantity = item.quantity,
                unitPrice = if (productId == null) item.effectiveUnitPriceCents.centsToPesos() else null,
                modifierIds = item.selectedModifiers.map { it.modifierId },
                notes = item.itemNote,
                isCortesia = item.isCortesia,
                cortesiaReason = item.cortesiaReason,
                itemDiscountId = item.itemDiscountId,
                // Como la venta sin internet (`armarPedidoParaMobile`): el precio visto viaja sólo con la hora de su menú.
                displayedUnitPrice = item.unitPriceCents.takeIf { productId != null && item.catalogAt != null },
                displayedModifierPrices = item.selectedModifiers.associate { it.modifierId to it.priceInCents }
                    .takeIf { it.isNotEmpty() && productId != null && item.catalogAt != null },
                catalogAt = item.catalogAt.takeIf { productId != null },
                automatico = item.automaticoVigente,
                agregadoEn = item.agregadoEn,
                quitados = item.quitadas.toList().ifEmpty { null },
            )
        }

        val grossSubtotalCents = current.items.sumOf { it.grossLineCents() }

        // When `orderDiscount` is null but `manualDiscountCents` > 0, the
        // freeform manual discount travels as `discount`; backend treats it
        // as an unbacked reduction with no Discount entity. Con cupón o con un descuento del catálogo (el del cliente incluido) viaja
        // lo que muestra el carrito: el SERVIDOR lo calcula al centavo y lo compara; si cambió, lo dice (antes iba 0 y lo rechazaba).
        val cupon = current.couponCode
        val discountForWire = if (current.orderDiscount != null) current.discountCents else current.manualDiscountCents

        return TpvCreateOrderWithItemsRequest(
            items = requestItems,
            staffId = staffId,
            // Lo que dice la hoja (`CartDetailsSheet`): así sale en la cocina y en los reportes del dueño (hz:0dc01bdd:D2 y D3).
            orderType = current.tipoDelPedido,
            source = "TPV",
            customerId = customerId,
            discount = discountForWire.centsToPesos(),
            // El id de un cupón no es de un descuento del catálogo: un id de cupón aquí era el 400 que no dejaba cobrar (D5).
            orderDiscountId = current.orderDiscount?.id?.takeIf { cupon == null && it.isNotBlank() },
            couponCode = cupon,
            taxAmount = BigDecimal.ZERO,
            tip = BigDecimal.ZERO,
            subtotal = grossSubtotalCents.centsToPesos(),
            total = current.totalCents.centsToPesos(),
            note = current.orderNote,
            referralCode = current.referido?.codigo,
        )
    }

    /**
     * Lo que hace que sea la MISMA venta. El tipo de pedido no cuenta (hz:0dc01bdd:D3): si se perdió la respuesta y la cajera lo cambia, el
     * SERVIDOR devuelve la venta que ya existía y le corrige el tipo; con otra llave quedaban dos. Igual quién recomendó
     * (hz:0dc01bdd:D17, Codex r2 #1): manda el último código, y con otra llave «Pagar después» dejaba dos cuentas por cobrar.
     */
    private fun huellaDe(pedido: TpvCreateOrderWithItemsRequest) =
        pedido.copy(orderType = OrderType.DINE_IN, referralCode = null).toString()

    /**
     * La llave de la venta (= `externalId` de la orden = llave de la venta local). Idempotencia por venta (retry-safety): si el pedido
     * es IDÉNTICO al del intento anterior (la respuesta se perdió y el cajero volvió a picar, o el carrito volvió tras morir el proceso),
     * se reusa la misma llave y el backend devuelve la orden original en vez de crear otra — que en free-cart ($0) significaba segunda
     * deducción de stock. Si el carrito CAMBIÓ, la huella difiere y nace llave nueva: jamás se puede recibir de vuelta una orden con los
     * items viejos (sólo el precio que corrige el SERVIDOR conserva la llave: [crearOrdenEnLinea]). Al CREARSE la orden (o guardarse la
     * venta) la llave se olvida — reusarla entre dos ventas devolvería la anterior.
     */
    private fun llaveDelIntento(pedido: TpvCreateOrderWithItemsRequest): String {
        val huella = huellaDe(pedido)
        return orderAttemptExternalId.takeIf { orderAttemptFingerprint == huella }
            ?: UUID.randomUUID().toString().also {
                orderAttemptExternalId = it
                orderAttemptFingerprint = huella
            }
    }

    /**
     * Crea la orden. Si la venta lleva cortesía (una línea, o un descuento manual que deja los productos en $0) y la cajera no tiene
     * el permiso, pide el PIN de un gerente y manda su token de un solo uso en `X-Permission-Override`. Un 403 `orders:comp` pide el
     * PIN forzado y reintenta UNA vez con la MISMA petición (mismo `externalId`: si la primera sí creó la orden, el servidor la devuelve).
     */
    private val TEXTO_NO_CONFIRMADA_COBRAR = "No pudimos confirmar la venta. Toca Cobrar otra vez"
    private val TEXTO_VENTA_EN_DUDA = "No pudimos confirmar la venta. Revisa las órdenes antes de volver a cobrar"

    /**
     * [pagarDespues] (D36): la intención de la venta, que el SERVIDOR guarda en `Order.payLater` — `null` al cobrar, la cuenta en
     * «Pagar después». Va al MANDAR, como la llave: no entra en la huella de [llaveDelIntento] (Codex D36 r1 #3).
     */
    private suspend fun crearOrdenEnLinea(
        venueId: String,
        pedido: TpvCreateOrderWithItemsRequest,
        llave: String,
        pagarDespues: CuentaAMandar?,
    ): Result<Order> {
        // D1: la autorización del PIN para el descuento del cliente va en el CUERPO (el encabezado es de la cortesía), y sólo mientras
        // el descuento puesto sea el del cliente (tras «Quitar» u otro descuento se queda en el carrito, pero ya no viaja).
        val peticion = pedido.copy(
            externalId = llave,
            autorizacionDelDescuento = _cartState.value.let { c -> c.autorizacionDelDescuento.takeIf { c.descuentoEsDelCliente } },
            payLater = pagarDespues != null,
        )
        var token: String? = null
        // 4d: el PIN del descuento a mano o del cupón viaja en el CUERPO, atado a ESTA llave y a ESTE importe; el servidor lo gasta al
        // crear la venta.
        val autorizable = descuentoAutorizable(_cartState.value)
        var pinDelDescuento: String? = pinGuardadoDelDescuento?.takeIf { it.llave == llave && it.descuento == autorizable }?.token
        // «Sin autorizar» sólo si sabemos que esta llave nunca salió. Si ya salió (o volvió de disco), la orden pudo crearse y se dice.
        fun sinAutorizar(texto: String) =
            Result.failure<Order>(Exception(if (llave == llaveMandada || llave == llaveRecuperada) TEXTO_VENTA_EN_DUDA else texto))
        suspend fun enviar(): Result<Order> {
            llaveMandada = llave // ANTES de la red
            val cuerpo = pinDelDescuento?.let { peticion.copy(autorizacionDelDescuento = it) } ?: peticion
            val mandar = suspend { orderRepository.createOrderWithItems(venueId = venueId, request = cuerpo, overrideToken = token) }
            if (pagarDespues == null) return mandar()
            val sinPin = token == null && pinDelDescuento == null
            return mandarCuenta(venueId, llave, pagarDespues, pagarDespues.subeSola && sinPin, mandar)
        }
        suspend fun autorizarElDescuento(d: DescuentoConPin, forzar: Boolean): Result<String?> =
            when (val auth = pedirPinDelDescuento(venueId, llave, d, forzar)) {
                is Autorizacion.ConPin -> Result.success(auth.token).also {
                    pinGuardadoDelDescuento = PinDelDescuento(llave, d, auth.token)
                }
                Autorizacion.NoHaceFalta -> Result.success(null)
                Autorizacion.Cancelada ->
                    sinAutorizar(if (d.etiqueta == "cupon") "Cupón sin autorizar" else "Descuento sin autorizar").map { null }
                is Autorizacion.Negada -> sinAutorizar(auth.texto).map { null }
                null -> sinAutorizar("No se pudo autorizar el descuento").map { null }
            }
        if (llevaCortesia(_cartState.value)) {
            token = when (val auth = pedirPinDeCortesia(venueId, forzar = false)) {
                is Autorizacion.ConPin -> auth.token
                Autorizacion.NoHaceFalta -> null
                Autorizacion.Cancelada -> return sinAutorizar("Cortesía sin autorizar")
                is Autorizacion.Negada -> return sinAutorizar(auth.texto)
                null -> return sinAutorizar("No se pudo autorizar la cortesía")
            }
        }
        // Sólo si la sesión de AHORA no tiene el permiso (con permiso propio viaja como siempre, sin PIN).
        if (autorizable != null && pinDelDescuento == null && !permissionsRepository.hasPermission(autorizable.permiso)) {
            pinDelDescuento = autorizarElDescuento(autorizable, forzar = false).getOrElse { return Result.failure(it) }
        }
        var resultado = enviar()
        // 4d: el servidor dice que la sesión ya no tiene el permiso (se lo quitaron): se pide el PIN y se manda UNA vez más.
        if (autorizable != null && pinDelDescuento == null &&
            (resultado.exceptionOrNull() as? PermisoRequeridoException)?.required == autorizable.permiso
        ) {
            pinDelDescuento = autorizarElDescuento(autorizable, forzar = true).getOrElse { return Result.failure(it) }
            if (pinDelDescuento != null) resultado = enviar()
        }
        val rechazo = resultado.exceptionOrNull() as? PermisoRequeridoException
        if (rechazo?.required == "orders:comp") {
            token = when (val auth = pedirPinDeCortesia(venueId, forzar = true)) {
                is Autorizacion.ConPin -> auth.token
                Autorizacion.NoHaceFalta -> return Result.failure(Exception(textoDePermiso(rechazo.required, rechazo.message.orEmpty())))
                Autorizacion.Cancelada -> return sinAutorizar("Cortesía sin autorizar")
                is Autorizacion.Negada -> return sinAutorizar(auth.texto)
                null -> return sinAutorizar("No se pudo autorizar la cortesía")
            }
            resultado = enviar()
        }
        // Con token, nada se encola: la reproducción local va por /mobile sin token y daría 403 con el efectivo ya cobrado.
        // Volver a tocar Cobrar es seguro (misma llave: el servidor devuelve la orden si sí se creó).
        if ((token != null || pinDelDescuento != null) && resultado.exceptionOrNull()?.let { pasaALaVentaLocal(it) } == true) {
            // El PIN del descuento se guarda para ESTA llave: «Cobrar» otra vez no le vuelve a pedir el PIN al gerente.
            return Result.failure(Exception(TEXTO_NO_CONFIRMADA_COBRAR))
        }
        // Una respuesta (creada o rechazada) cierra lo del PIN guardado: si fue rechazo, el siguiente «Cobrar» lo pide otra vez
        // (Codex código r1 #4: antes el 403 salía antes de esta línea y el PIN rechazado se volvía a mandar).
        pinGuardadoDelDescuento = null
        (resultado.exceptionOrNull() as? PermisoRequeridoException)?.let {
            return Result.failure(Exception(textoDePermiso(it.required, it.message.orEmpty())))
        }
        // hz:2790c379:D3: el dueño cambió un precio con el producto ya en la cuenta. No se creó nada: la cuenta queda con los de hoy, el
        // menú se pone al día y la cajera ve el total nuevo antes de volver a tocar.
        (resultado.exceptionOrNull() as? PreciosCambiaronException)?.let {
            val corregida = _cartState.updateAndGet { cuenta -> cuenta.conPreciosDeHoy(it.cambios) }
            // Codex D3 r1 #2 y #4: sigue siendo la MISMA venta, con su llave (si el primer envío todavía andaba por ahí, el segundo toque
            // encuentra ésa y no nace otra cuenta), y así queda en el aparato (si se apaga antes, no vuelve con el precio de antes).
            orderAttemptFingerprint = huellaDe(pedidoEnLinea(corregida, pedido.staffId, pedido.customerId))
            if (pagarDespues == null) guardarCarrito(venueId, llave, corregida, _selectedCustomer.value) // la otra ya volvió corregida
            refreshProducts()
            val boton = if (pagarDespues != null) "Confirmar Pagar después" else "Cobrar"
            val aviso = listOfNotNull(avisoDeCambioDePrecio(it.cambios), "Revisa el total y toca «$boton» otra vez.").joinToString("\n")
            return Result.failure(IllegalStateException(aviso))
        }
        // na9d2cff: una venta con dinero conserva su llave hasta vaciar el carrito; sin ella, el segundo «Cobrar» crearía OTRA venta completa.
        return resultado.onSuccess { if (it.paidAmount.signum() <= 0) olvidarLlave() }
    }

    /** `null` = el coordinador falló (no se pudo autorizar). */
    private suspend fun pedirPinDeCortesia(venueId: String, forzar: Boolean): Autorizacion? = try {
        autorizacionDeGerente.paraCortesia(venueId, "Para cobrar con cortesía", forzar)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "No se pudo autorizar la cortesía")
        null
    }

    /**
     * 4d: el PIN del descuento a mano o del cupón, atado a la venta (su llave, el `externalId`) y al importe que vio el gerente, como el
     * `descuento-venta` del POS (D21). `null` = el coordinador falló.
     */
    private suspend fun pedirPinDelDescuento(venueId: String, llave: String, d: DescuentoConPin, forzar: Boolean): Autorizacion? = try {
        val importe = ReportPaymentBlock.money(d.centavos.centsToPesos())
        autorizacionDeGerente.paraPermiso(
            venueId = venueId,
            permisoLocal = d.permiso,
            permisoServidor = d.permiso,
            motivo = if (d.etiqueta == "cupon") "Cupón de $importe" else "Descuento de $importe",
            operationKey = "descuento-venta:${d.etiqueta}:$llave:m${d.centavos}",
            forzar = forzar,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "No se pudo autorizar el descuento")
        null
    }

    /** 4d: descuento a mano (no del catálogo) que esta sesión no puede poner sola: lo autoriza un gerente con su PIN al cobrar. */
    private suspend fun descuentoAManoSinPermiso(c: CartState): Boolean =
        c.orderDiscount == null && c.manualDiscountCents > 0 && !permissionsRepository.hasPermission("discounts:apply")

    /** Una línea de cortesía, o un descuento manual que deja los productos en $0 (en centavos, del carrito). */
    private fun llevaCortesia(c: CartState): Boolean =
        c.items.any { it.isCortesia } ||
            (c.manualDiscountCents > 0 && c.subtotalCents - c.manualDiscountCents <= 0)

    // ─────────────────────────────────────────────────────────────────────
    // 💵 «Cobrar» sin red: el carrito a medias y la venta en $0
    // ─────────────────────────────────────────────────────────────────────

    /** «Imprimir ticket» del diálogo «Venta en $0 guardada»: el impresor de la pantalla de éxito, con los renglones de la venta. */
    suspend fun imprimirVentaGuardada(venta: VentaLocal): Result<Unit> = impresoraDeVentaGuardada.imprimir(venta)

    /** El cajero ya vio que la venta guardada terminó (`exito_mostrado = 1`): al reabrir no se le vuelve a avisar. */
    fun ventaGuardadaVista(llave: String) {
        val mostrada = _ventaSinMostrar.value?.venta ?: _ventaEnCeroGuardada.value
        if (mostrada?.llave != llave || mostrada.venueId != secureStorage.getVenueId()) return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            candado.mientras {
                try {
                    ventaSinRed.marcarVentaVista(llave)
                    if (secureStorage.getVenueId() == mostrada.venueId) {
                        val siguiente = ventaSinRed.ultimaVentaSinMostrar(mostrada.venueId)
                        if (secureStorage.getVenueId() == mostrada.venueId) _ventaSinMostrar.value = siguiente
                    }
                    Result.success(Unit)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (secureStorage.getVenueId() == mostrada.venueId) {
                        _errorRecuperacion.value = "No se pudo confirmar la venta guardada. Se conserva; vuelve a intentar."
                    }
                    Result.failure(e)
                }
            }
            // Cambiar de sucursal pudo esperar este candado. Ahora se recupera la que sigue activa.
            if (secureStorage.getVenueId() != mostrada.venueId) actualizarEstadoDeCobrar()
        }
    }

    /**
     * Al abrir Cobrar: si quedó un carrito a medias (guardado antes de la red, sin fila de pago, de menos de 24 h), vuelve con SU llave
     * y se avisa. Queda a nombre de quien tiene la sesión ahora (precedente del founder, 20-oct: la venta es de quien la termina). Si
     * ya hay otra venta en el carrito, no se pisa.
     */
    private suspend fun restaurarCarritoAMedias() {
        val venueId = secureStorage.getVenueId() ?: return
        // Al volver con el MISMO ViewModel (Atrás desde pago), su copia en memoria tampoco se puede cobrar otra vez.
        // Sólo se consume si sigue siendo el mismo intento: un carrito nuevo o editado conserva sus artículos.
        val llave = orderAttemptExternalId
        val actual = _cartState.value
        val staff = staffDe(actual)
        if (llave != null && staff != null && orderAttemptFingerprint == huellaDe(pedidoEnLinea(actual, staff, _selectedCustomer.value?.id)) &&
            pendingPaymentDao.existeFilaConLlave(llave) && secureStorage.getVenueId() == venueId) {
            _cartState.value = CartState()
            _selectedCustomer.value = null
            _avisoDescuentoDelCliente.value = null
            soltarDescuentosEnCamino()
            olvidarReferido()
            olvidarLlave()
        }
        val aMedias = ventaSinRed.carritoParaRestaurar(venueId) ?: return
        if (secureStorage.getVenueId() != venueId) return
        if (!_cartState.value.isEmpty) {
            Timber.w("🛒 La venta a medias no se restaura: ya hay otra venta en el carrito")
            return
        }
        val sesion = secureStorage.getStaffId()?.takeIf { it.isNotBlank() }
        val cart = if (sesion == null) aMedias.cart else aMedias.cart.copy(
            selectedStaffId = sesion,
            selectedStaffName = secureStorage.getStaffName().orEmpty().ifBlank { "Staff" },
        )
        val staffId = staffDe(cart) ?: return
        _cartState.value = cart
        _selectedCustomer.value = aMedias.cliente
        cart.referido?.let {
            _referralCode.value = it.codigo
            _referralValidation.value = ReferralCaptureUiState.Valid(it.nombre, it.porcentaje)
        }
        // Su llave para su carrito: el siguiente «Cobrar» sin cambios reusa la misma (ver [llaveDelIntento]).
        orderAttemptExternalId = aMedias.llave
        llaveGuardada = aMedias.llave
        llaveRecuperada = aMedias.llave // pudo salir antes de morir el proceso: no sabemos
        orderAttemptFingerprint = huellaDe(pedidoEnLinea(cart, staffId, aMedias.cliente?.id))
        // D1: quien la retoma puede no tener el permiso; sólo el aviso (el carrito y su llave no cambian), y «Cobrar» lo vuelve a revisar.
        revisarDescuentoDelCliente(soloAviso = true)
        _aviso.value = AVISO_VENTA_RECUPERADA
        Timber.i("🛒 Venta a medias restaurada (${cart.itemCount} artículos)")
    }

    // Va AL FINAL de la clase a propósito: las propiedades de arriba (la llave del intento, el candado) ya están inicializadas cuando
    // esto corre, aunque la lectura no espere nada (en las pruebas el aparato está en memoria).
    init {
        actualizarEstadoDeCobrar()
        refreshProducts()
    }

    private fun sesionActual() = secureStorage.getVenueId() to secureStorage.getStaffId()

    private fun necesitaInternet(): Boolean {
        if (connectionStateManager.hasInternet()) return false
        _aviso.value = "Necesita internet"
        return true
    }

    private suspend fun errorParaCobrar(cart: CartState): String? {
        if (!recuperacionVerificada || _errorRecuperacion.value != null || venueObservado != secureStorage.getVenueId()) {
            return "No se ha podido recuperar la venta anterior. Vuelve a intentar antes de cobrar."
        }
        if (_ventaSinMostrar.value != null) return "Revisa primero la venta que ya quedó cobrada y guardada."
        if (!cart.cabeEnLaTerminal) return "Esta venta es demasiado grande para la terminal. Cóbrala en varias partes"
        val sesion = sesionActual()
        // 4d: el descuento a mano sin permiso lo autoriza un gerente al cobrar; sin red no se puede pedir el PIN.
        if (descuentoAManoSinPermiso(cart) && !connectionStateManager.hasInternet()) return TEXTO_DESCUENTO_SIN_RED
        // D1: un carrito restaurado (otra cajera, permiso revocado) no se cobra rebajado sin permiso ni PIN. Sin red el PIN no se
        // puede pedir: se dice lo de la red (el freno de la venta local diría lo mismo).
        if (cart.descuentoEsDelCliente && cart.autorizacionDelDescuento == null && !permissionsRepository.hasPermission("discounts:apply")) {
            return if (connectionStateManager.hasInternet()) {
                "Tu puesto no puede aplicar el descuento de ${nombreDelCliente()}. Pide autorización o quítalo."
            } else {
                textoDescuentoSinRed()
            }
        }
        return if (sesion == sesionActual()) null else "La sesión cambió. Vuelve a Cobrar para continuar."
    }

    private fun nombreDelCliente(): String = nombreParaElDescuento(_selectedCustomer.value)

    private fun textoDescuentoSinRed() =
        "Sin conexión: el descuento de ${nombreDelCliente()} necesita internet. Quítalo o cobra cuando vuelva la red"

    /** Al volver de un cobro o cambiar de negocio se vuelve a leer Room; nunca se toma una lectura fallida por ausencia. */
    fun actualizarEstadoDeCobrar() {
        val contexto = sesionActual()
        if (contextoDelCatalogo != contexto) {
            contextoDelCatalogo = contexto
            versionDelCatalogo++
            refreshJob?.cancel()
            generacionDelContexto++
            refreshVenueId = null
            _isLoading.value = false
            _products.value = emptyList()
            _categories.value = emptyList()
            _errorCatalogo.value = null
            _aviso.value = null
        }
        val venueId = contexto.first
        if (venueObservado != venueId) {
            val anterior = venueObservado
            venueObservado = venueId
            recuperacionVerificada = false
            _ventaSinMostrar.value = null
            _ventaEnCeroGuardada.value = null
            _errorRecuperacion.value = null
            if (anterior != null) {
                _cartState.value = CartState(selectedStaffId = secureStorage.getStaffId().orEmpty(), selectedStaffName = secureStorage.getStaffName().orEmpty())
                _selectedCustomer.value = null
                _avisoDescuentoDelCliente.value = null
                soltarDescuentosEnCamino()
                olvidarReferido()
                olvidarLlave()
            }
            contadoresJob?.cancel()
            _avisoSinConexion.value = null
            if (venueId != null) contadoresJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    combine(pendingPaymentDao.contarVentasGuardadas(venueId), pendingPaymentDao.contarConProblema(venueId),
                        connectionStateManager.connectionState, ventaSinRed.cuentasPorSubir, candado.activo) { guardadas, problemas, conexion, cuentas, _ ->
                        // La que esta pantalla está mandando AHORA no se anuncia: la franja aparecería un segundo y empujaría los botones.
                        val (suben, revisar) = cuentas.filter { it.venueId == venueId && it.llave != orderAttemptExternalId }.partition { it.estado == CuentaPorSubir.Estado.POR_SUBIR }
                        AvisoSinConexion(!conexion.hasInternet, guardadas + suben.size, problemas, revisar.size)
                            .takeIf { it.sinRed || it.guardadas > 0 || it.conProblema > 0 || it.cuentasPorRevisar > 0 }
                    }.collect { if (secureStorage.getVenueId() == venueId) _avisoSinConexion.value = it }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Timber.e(e, "No se pudieron leer los contadores de ventas guardadas")
                    _aviso.value = "No se pudieron leer las ventas guardadas. Vuelve a intentar."
                }
            }
        }
        permisosJob?.cancel()
        _canCompItems.value = false
        _canApplyDiscount.value = false
        _canRedeemCoupons.value = false
        permisosDe = null
        val dueno = sesionActual()
        permisosJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val descuento = permissionsRepository.hasPermission("discounts:apply")
                val cortesia = permissionsRepository.hasPermission("orders:comp")
                val cupones = permissionsRepository.hasPermission("coupons:redeem")
                if (sesionActual() == dueno) {
                    permisosDe = dueno
                    _canApplyDiscount.value = descuento
                    _canCompItems.value = cortesia
                    _canRedeemCoupons.value = cupones
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Timber.e(e, "No se pudieron leer los permisos de Cobrar")
            }
        }
        if (recuperacionJob?.isActive == true || candado.activo.value) return
        recuperacionJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            candado.mientras {
                var recuperada = false
                while (!recuperada) {
                    val negocio = secureStorage.getVenueId() ?: return@mientras Result.success(Unit)
                    recuperacionVerificada = false
                    try {
                        restaurarCarritoAMedias()
                        val pendiente = ventaSinRed.ultimaVentaSinMostrar(negocio)
                        if (secureStorage.getVenueId() != negocio) continue
                        _ventaSinMostrar.value = pendiente
                        _errorRecuperacion.value = null
                        recuperacionVerificada = true
                        recuperada = true
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (secureStorage.getVenueId() != negocio) continue
                        Timber.e(e, "No se pudo recuperar la venta guardada")
                        _errorRecuperacion.value = "No se pudo leer la venta anterior. Se conserva en la terminal; vuelve a intentar antes de cobrar."
                        return@mientras Result.failure(e)
                    }
                }
                Result.success(Unit)
            }
        }
    }
}

/** Lo que espera la cajera en «Pagar después» antes de dejarla en la terminal. */
internal const val ESPERA_DE_PAGAR_DESPUES_MS = 10_000L
private const val AVISO_VENTA_RECUPERADA = "Recuperamos la venta que estaba a medias"
private const val TEXTO_NO_SE_GUARDO_LA_VENTA = "No se pudo guardar la venta en la terminal. Intenta de nuevo."

// Converts internal integer-cents math to BigDecimal pesos for wire format.
// The new TPV /tpv/.../orders/with-items endpoint accepts pesos as decimals
// matching the rest of the /tpv API.
private fun Int.centsToPesos(): BigDecimal =
    BigDecimal(this).divide(BigDecimal(100), 2, java.math.RoundingMode.HALF_UP)

// Strips diacritics (acentos, ñ→n) and lowercases so search treats
// "datiles" and "Dátiles" as the same string. Uses NFD normalization +
// removes the combining mark range (\\p{M}) to peel off accents without
// touching base letters. Cheap enough to run per-keystroke against the
// product catalog (typically <500 items).
internal fun String.normalizeForSearch(): String =
    java.text.Normalizer.normalize(this.trim(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "")
        .lowercase()

// ─────────────────────────────────────────────────────────────────────────
// Mapping helpers (CartItem ↔ SavedCartItem)
// ─────────────────────────────────────────────────────────────────────────

private fun CartItem.toSavedCartItem(): SavedCartItem = SavedCartItem(
    productId = (type as? CartItemType.ProductItem)?.productId,
    name = name,
    unitPriceCents = unitPriceCents,
    quantity = quantity,
    modifiers = selectedModifiers,
    note = itemNote,
    isCortesia = isCortesia,
    cortesiaReason = cortesiaReason,
    priceAdjustmentCents = priceAdjustmentCents,
    itemDiscountId = itemDiscountId,
)

private fun Discount.toSaved(): SavedDiscount = SavedDiscount(
    id = id,
    name = name,
    typeName = type.name,
    value = value.toPlainString(),
)

/** 4d: el descuento a mano sin permiso lo autoriza un gerente con su PIN, y pedirlo necesita red. */
const val TEXTO_DESCUENTO_SIN_RED = "Necesitas conexión para pedir autorización. Quita el descuento o cobra cuando vuelva la red"

/** hz:nube0000:na9d2cff: el SERVIDOR ya dijo que esta venta tiene un pago; sin red no se cobra el total. */
const val TEXTO_CON_DINERO_SIN_RED = "Sin conexión: esta venta ya tiene un pago. Toca Cobrar otra vez cuando vuelva el internet."

/** 🔴 El cupón es online a propósito: necesita validarse. Sin red se dice, y se reintenta o se quita. El mismo texto que **ANDROID**. */
const val TEXTO_CUPON_SIN_RED = "Sin conexión: el cupón necesita internet. Reintenta cuando vuelva la conexión, o quita el cupón para cobrar sin él."

/** hz:0dc01bdd:D16 · La venta, el cliente o el descuento cambiaron antes de que contestara el cupón: la cajera decide si lo vuelve a poner. */
const val TEXTO_CUPON_DE_OTRA_VENTA = "El cupón no se aplicó: la venta cambió mientras se validaba."

/**
 * hz:5fad4f26:D14 · Lo que se cobra de una orden recién creada SIN cupón: lo que el SERVIDOR dice que la orden debe, si está a un centavo o
 * menos de lo que calculó la terminal (lo único que el SERVIDOR acepta) y no es un $0 que la pantalla no ve. Si no, `null` y se cobra lo
 * de la pantalla, exactamente como antes: un saldo lejano, o $0 contra una pantalla que cobra, sólo sale de un reintento sobre una orden
 * que otro cambió o pagó, o de una respuesta rara, y nunca se anuncia como cortesía por eso.
 */
internal fun totalDelServidorParaCobrar(totalDelServidor: BigDecimal, totalDeLaPantallaCents: Int): BigDecimal? {
    val centavos = runCatching { totalDelServidor.setScale(2, java.math.RoundingMode.HALF_UP).movePointRight(2).longValueExact() }
        .getOrNull() ?: return null
    val cerca = centavos >= 0 && kotlin.math.abs(centavos - totalDeLaPantallaCents) <= 1
    // $0 del SERVIDOR contra una pantalla que cobra puede ser una orden que otro ya pagó: ahí no se anuncia cortesía (Codex D14 r2 #2).
    // Al revés ($0.01 del SERVIDOR contra una pantalla en $0) la orden sí lo debe y se cobra, como con cupón (D5).
    val ceroQueLaPantallaNoVe = centavos == 0L && totalDeLaPantallaCents != 0
    return totalDelServidor.takeIf { cerca && !ceroQueLaPantallaNoVe }
}
