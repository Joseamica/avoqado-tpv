package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.NetworkMonitor
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.payment.presentation.RevisionDelLector
import com.jaac.avoqado_tpv.features.tables.data.SIN_CUENTA_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.COBRO_CON_LO_DE_ESTA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.data.SALDO_NO_RECUPERADO
import com.jaac.avoqado_tpv.features.tables.data.CAMBIOS_SIN_SINCRONIZAR
import com.jaac.avoqado_tpv.features.tables.data.CUENTA_SE_ACTUALIZA
import com.jaac.avoqado_tpv.features.tables.data.DESHACER_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_POR_REVISAR
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_SIN_SINCRONIZAR
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_REGISTRANDOSE
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SIN_REGISTRAR
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SUBIENDOSE
import com.jaac.avoqado_tpv.features.tables.data.DineroDeTarjetaDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.data.DineroPropio
import com.jaac.avoqado_tpv.features.tables.data.laLecturaNoTraeDineroPropio
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.SaldoSinRed
import com.jaac.avoqado_tpv.features.tables.data.SaldoVisto
import com.jaac.avoqado_tpv.features.tables.data.SEPARADA_POR_CONFIRMAR
import com.jaac.avoqado_tpv.features.tables.data.SEPARADA_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.SepararCuenta
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableDiscount
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableServiceCharge
import com.jaac.avoqado_tpv.features.tables.domain.model.JuntadaCon
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import javax.inject.Inject

/**
 * Cómo se está dividiendo el cobro en curso — espejo de `SplitType` de
 * `features/payment/domain/model/SplitType.kt` (ese archivo vive bajo
 * `features/payment/`, así que este módulo NO lo importa — regla dura del
 * plan de que `features/tables/` no depende de `features/payment/`). El
 * `wireValue` es el MISMO string que el server espera en `splitType`
 * (`recordPaymentBodySchema`) — solo para el camino de TARJETA, que reusa el
 * contrato ya probado de `SplitByProductScreen`/`SplitByPersonScreen` vía
 * `AppNavigation.kt`. El camino de EFECTIVO no lo manda — `PAY_CASH` no
 * conoce `splitType`, solo un `amountCents` ya resuelto (ver KDoc de
 * [TablesRepository.payCash]).
 */
enum class CheckoutSplitType(val wireValue: String, val label: String) {
    FULLPAYMENT("FULLPAYMENT", "Cuenta completa"),
    CUSTOMAMOUNT("CUSTOMAMOUNT", "Monto personalizado"),
    EQUALPARTS("EQUALPARTS", "Partes iguales"),
    /**
     * "Por artículo". 🔴 Hueco de producto documentado (no arreglable desde
     * aquí sin tocar el server): `PAY_CASH` no acepta `paidProductsId`, así
     * que EFECTIVO + PERPRODUCT no existe hoy — la pantalla deshabilita ese
     * combo con la razón visible. TARJETA sí lo soporta completo (mismo
     * contrato que la ruta legacy).
     */
    PERPRODUCT("PERPRODUCT", "Por producto"),
}

/**
 * Payload para el cargo con TARJETA — [TableCheckoutScreen] lo construye y se
 * lo entrega a `AppNavigation.kt` (dueño de la costura hacia "Cobrar"), que lo
 * traduce en las MISMAS claves de `savedStateHandle` que
 * `SplitByProductScreen`/`SplitByPersonScreen` ya usan (`initialAmount`,
 * `orderId`, `splitType`, `equalPartsPartySize`, `equalPartsPayedFor`,
 * `paidProductIds`) antes de `navController.navigate(getPaymentRoute())`.
 * Este archivo NUNCA llama `getPaymentRoute()` ni toca `PaymentScreen`/
 * `PaymentViewModel` — ver `.claude/rules` del founder: "Cobrar" es
 * intocable.
 */
data class CardChargeRequest(
    val orderId: String,
    val orderNumber: String?,
    val amount: BigDecimal,
    /**
     * SIEMPRE `false` — regla dura de la Task 8: el cargo con tarjeta apunta
     * a la orden YA EXISTENTE de la mesa, nunca crea una orden nueva. Campo
     * literal (no derivado) para que quede explícito en cada test/caller que
     * lee este payload, tal como pide el test del plan
     * (`el_cobro_apunta_a_la_orden_de_la_mesa_y_NO_crea_una_nueva`).
     */
    val createsNewOrder: Boolean = false,
    val splitType: CheckoutSplitType = CheckoutSplitType.FULLPAYMENT,
    val equalPartsPartySize: Int? = null,
    val equalPartsPayedFor: Int? = null,
    val paidProductIds: List<String> = emptyList(),
    /**
     * D9 (12-nov): la propina que el mesero escribió en «Propina (opcional)», en pesos. Antes no
     * viajaba y «Cobrar» la volvía a preguntar (o la perdía si la pregunta de propina estaba
     * apagada). `AppNavigation.kt` la pasa como `propinaYaElegidaCents` cuando es > 0.
     */
    val tipAmount: BigDecimal = BigDecimal.ZERO,
) {
    /**
     * La propina en centavos para «Cobrar» (`propinaYaElegidaCents`), redondeada a 2 decimales como
     * cualquier monto en pesos; `null` si no hay propina (cero o negativa): entonces «Cobrar» la
     * pregunta como siempre.
     */
    val propinaEnCentavos: Long?
        get() = tipAmount.setScale(2, RoundingMode.HALF_UP)
            .takeIf { it > BigDecimal.ZERO }
            ?.movePointRight(2)
            ?.longValueExact()
}

/**
 * Resultado a mostrar tras un cobro en EFECTIVO — cierra la asimetría con
 * TARJETA (que hoy SÍ termina en la pantalla de éxito de "Cobrar", con
 * recibo). Ver KDoc de [TableCheckoutViewModel.payCash].
 *
 * - `receiptUrl`/`autofacturaAvailable` vienen del `digitalReceipt` que
 *   `applyPayCash` (server) YA regresaba en el ack y que este cliente
 *   descartaba — ver KDoc de [TablesRepository.PayCashOutcome]. Nulo cuando
 *   [queued] es true (el intent sigue PENDING, el server no ha generado
 *   recibo todavía) — se sabe igual que el cobro se guardó por el `notice`
 *   compartido ("Sin conexión — cobro guardado…").
 * - `isSettlingPayment` = ESTE cobro dejó el restante en cero (mismo cálculo
 *   que decide si la mesa se libera en [TableCheckoutViewModel.onPaymentCompleted]).
 *   Es la ÚNICA señal que debe controlar cualquier invitación a calificar la
 *   visita — pedirlo en cada pago de una cuenta dividida crearía un review
 *   por split para la MISMA visita (`Review.paymentId` es único pero
 *   `Review.venueId` promedia todos, así que 4 reviews de una sola mesa
 *   sesgan el promedio del venue — verificado contra
 *   `avoqado-server/prisma/schema.prisma:3716`).
 */
data class CashReceiptSummary(
    val amount: BigDecimal,
    val tipAmount: BigDecimal,
    val totalAmount: BigDecimal,
    val orderNumber: String?,
    val receiptUrl: String?,
    val autofacturaAvailable: Boolean,
    val queued: Boolean,
    val isSettlingPayment: Boolean,
    /** hz:d9cc7052:D2 (3b): con cuánto pagó el cliente, si el mesero usó «Calcular el cambio». Sólo se enseña: ni viaja ni entra a la caja. */
    val recibido: BigDecimal? = null,
    /** hz:9a3fa1e1:D4: la cuenta como estaba al cobrar, para el ticket en papel. `null` si no se había leído (mesa abierta sin internet). */
    val cuenta: OrderDetail? = null,
)

data class TableCheckoutState(
    val isLoading: Boolean = true,
    val check: OrderDetail? = null,
    val errorMessage: String? = null,
    /**
     * D19 (Codex r2 #7, r3 #3): el motivo del desenlace de un cobro en EFECTIVO que no entró (rechazado, en duda o sin poder
     * guardarse). Va aparte de [errorMessage] porque una relectura, una lectura fallida o cambiar la forma de dividir lo
     * borraban antes de verse. Sólo lo escribe el desenlace del cobro; lo limpia el siguiente cobro; la pantalla lo enseña una
     * vez y lo consume ([TableCheckoutViewModel.consumeAvisoDelCobro]).
     */
    val avisoDelCobro: String? = null,
    val notice: String? = null,
    /** hz:14c40593:D5 (H41): un efectivo de aquí entró a otra cuenta porque ésta se juntó con ella; ver [yaNoSeCobra]. */
    val cobroQuedoEn: String? = null,
    /**
     * D2 (hz:2a215c44:D2; Codex r3 #3 a r8): «Sin conexión: no pudimos confirmar el descuento…» de un descuento de producto o
     * categoría cuyo toque falló por red. Va en el pie hasta «Entendido», como [avisoDelCobro]: un aviso pasajero o escrito en la hoja
     * lo borraba una relectura, lo tapaba otro aviso o se perdía al cerrarse la hoja. Sólo lo escribe ese fallo y sólo lo quita
     * «Entendido»: el texto vale haya llegado o no el descuento, así que no hay que adivinarlo desde la cuenta (Codex r7 y r8).
     */
    val descuentoSinConexion: String? = null,

    /**
     * No-nulo justo después de un cobro en EFECTIVO exitoso/encolado — la UI
     * lo muestra como confirmación con recibo antes de que la pantalla se
     * cierre (o inmediatamente, si la cuenta sigue abierta). Se limpia con
     * [TableCheckoutViewModel.consumeCashReceipt].
     */
    val cashReceipt: CashReceiptSummary? = null,

    val splitType: CheckoutSplitType = CheckoutSplitType.FULLPAYMENT,
    val customAmountInput: String = "",
    val equalParts: Int = 2,
    val equalPartsPayingFor: Int = 1,
    /** hz:d0449812:D1: [equalParts] son las personas que FALTAN por pagar (ya se cobró o se intentó una parte), no todas las de la mesa. */
    val faltanPartes: Boolean = false,
    val selectedItemIds: Set<String> = emptySet(),
    /**
     * hz:9a3fa1e1:D4 (22-dic): lo que el mesero tecleó en «Propina (opcional)», tal cual. Es la única fuente: [tipAmount] sale de aquí. Antes
     * el campo pintaba el número ya convertido y perdía el punto: 12.50 se cobraba como $1,250.
     */
    val tipInput: String = "",

    val isOnline: Boolean = true,
    /**
     * D90 (PAX, 16-nov): `false` mientras el letrero «Sin internet» está puesto ([ConnectionStateManager]). Al volver
     * la red, el aparato avisa (→ [isOnline]) ~2 s antes de que la comprobación de conexión quite el letrero: la tarjeta espera
     * al letrero para no verse habilitada debajo de él.
     */
    val letreroConInternet: Boolean = true,
    /** hz:f0b1dac7:D1 (Codex r3 #3): el SERVIDOR contesta (no basta el Wi‑Fi: puede estar «conectado sin salida»). */
    val servidorContesta: Boolean = true,
    /** Lo que debe lo dice la cola de esta terminal: la cuenta nació aquí y no ha subido, o se separó algo de ella que no ha subido (hz:14c40593:D5). */
    val isProvisional: Boolean = false,
    val isProcessingCash: Boolean = false,
    /**
     * D9 (Codex r1 #2): «Tarjeta» ya se tocó y la navegación está abriendo «Cobrar» (puede esperar a que la PAX esté
     * lista). Mientras tanto ni efectivo ni otra tarjeta: una sola reserva de cobro, para que la misma propina no
     * salga en dos pagos. Lo apagan [TableCheckoutViewModel.cobroConTarjetaEntregado] o
     * [TableCheckoutViewModel.cobroConTarjetaNoSalio].
     */
    val isHandingOffToCard: Boolean = false,
    /**
     * D9 (encargo 49276c, 15-nov): esta pantalla ya le ENTREGÓ un cobro con tarjeta a «Cobrar» y todavía no ha vuelto a
     * leer la cuenta del servidor. Mientras sea `true`, [remaining] puede ser el de ANTES de la tarjeta (esta pantalla
     * sigue viva en la pila y, sin esto, no se recargaba al volver): ni efectivo ni otra tarjeta hasta que una lectura
     * que EMPEZÓ después de esa entrega lo confirme. Lo prende [TableCheckoutViewModel.cobroConTarjetaEntregado] y lo
     * apaga [TableCheckoutViewModel.loadCheck] al recibir esa lectura.
     */
    val saldoPorConfirmar: Boolean = false,
    /** D9: la lectura que confirma el saldo tras la tarjeta va en camino (el aviso dice «Revisando…»). */
    val revisandoSaldo: Boolean = false,

    /**
     * Restante a cobrar — pesos. Mesa del SERVIDOR: arranca en `TableSession.total` (sólo para pintar mientras carga) y manda
     * el cheque real al cargar. Mesa abierta sin red aquí: su saldo sin red (D86).
     */
    val remaining: BigDecimal = BigDecimal.ZERO,
    /**
     * D86: saldo sin red de una mesa que ESTA terminal abrió sin red (`null` mientras se calcula o si no es provisional).
     * Conocido = se cobra con él; en gris = el efectivo espera con su razón.
     */
    val saldoSinRed: SaldoSinRed? = null,
    /**
     * D86 (Codex r0 #1): esta terminal tiene algo sin subir de esta cuenta del SERVIDOR (un cobro, una ronda…): el saldo leído
     * no lo cuenta. Mientras no sea `null`, ni efectivo ni tarjeta.
     */
    val pendienteSinSubir: String? = null,
    /**
     * hz:80ad6cb1:D2 (paso B): el efectivo de ESTA terminal para esta cuenta que la última lectura del SERVIDOR todavía no cuenta (sigue en la
     * cola o acaba de subir). Sólo para pintar «Efectivo por confirmar»: mientras sea > 0, [pendienteSinSubir] ya frena el cobro.
     */
    val efectivoPorConfirmar: BigDecimal = BigDecimal.ZERO,
    /** D92: descuentos o cargos que van en camino al SERVIDOR: mientras no sea 0, ni efectivo ni tarjeta (la cuenta va a cambiar). */
    val cambiosEnCamino: Int = 0,
    /** hz:9a3fa1e1:D4: lecturas de la cuenta que el mesero está esperando: la que sigue a un descuento o la de «Reintentar». */
    val lecturasALaVista: Int = 0,
    /** La mesa ya se liberó (el restante llegó a cero) — ver [TableCheckoutViewModel.onPaymentCompleted]. */
    val tableReleased: Boolean = false,
    /** D8 (hz:1d10e3f9:D8): la lista de permisos dice que esta sesión no tiene «Cobrar»: ni efectivo ni tarjeta, con esta razón. */
    val sinPermisoDeCobrar: String? = null,
    /** hz:d9cc7052:D2: de quién puede ser la mesa según el último plano ([TablesRepository.ownership]). */
    val propiedad: TablesRepository.TableOwnership = TablesRepository.TableOwnership(),
    /** hz:14c40593:D5: qué se puede separar de la cuenta («Por producto»); `null` = no se sabe qué productos tiene. */
    val separable: SepararCuenta.Revisada? = null,
    /** La hoja «Separar cuenta», si está abierta. */
    val separar: HojaDeSeparar? = null,
    /** De qué cuenta se separó ésta («Deshacer separación»); `null` = no salió de otra, o no se sabe. */
    val deshacer: SepararCuenta.ParaDeshacer? = null,
    /** Está regresando a la original: deshaciendo, o juntándolas. */
    val deshaciendo: Boolean = false,
    /** Lo que contestó «Deshacer separación» cuando no se pudo: la ventana. */
    val noSePudoDeshacer: SepararCuenta.Desenlace.NoSePudo? = null,
    /** Se separó, o se deshizo, y la sesión ya es la de la otra cuenta: la pantalla vuelve a entrar a «Cobrar». */
    val cuentaNueva: Boolean = false,
) {
    /** hz:14c40593:D17: esta terminal ya le cobró y el SERVIDOR no lo sabe: ni descuentos ni cargos. El pie dice por qué ([efectivoBloqueadoPor]). */
    val conCobroPorSubir: Boolean get() = pendienteSinSubir in COBROS_POR_SUBIR

    /** hz:14c40593:D5: esta cuenta es parte de una separación que no ha subido, y se sabe cuánto debe. */
    val separada: Boolean get() = isProvisional && (saldoSinRed as? SaldoSinRed.Conocido)?.separada == true

    /** Por qué «Por producto» está en gris; `null` = abre la hoja. */
    val motivoParaNoSeparar: String?
        get() = separable?.motivo ?: esperaALaCuenta

    /** Por qué «Deshacer separación» está en gris; `null` = se puede (si es que sale, [deshacer]). */
    val motivoParaNoDeshacer: String?
        get() = deshacer?.let { para ->
            val sinRed = !isOnline || !letreroConInternet || !servidorContesta
            // La que no ha subido se deshace en la cola, también sin internet.
            para.motivo ?: DESHACER_SIN_RED.takeIf { sinRed && !para.sinSubir } ?: esperaALaCuenta
        }

    private val esperaALaCuenta: String?
        get() = CUENTA_SE_ACTUALIZA.takeIf { pendienteSinSubir != null || cambiosEnCamino > 0 || saldoPorConfirmar }

    /** La propina de [tipInput], en pesos. Vacía o a medio teclear («.») es cero; mal escrita también, pero entonces no se cobra. */
    val tipAmount: BigDecimal
        get() = tipInput.trim().takeUnless { propinaMalEscrita }?.toBigDecimalOrNull() ?: BigDecimal.ZERO

    val propinaMalEscrita: Boolean get() = !montoConCentavos(tipInput)

    /**
     * hz:d9cc7052:D2 (Codex r1 #5): la cuenta LEÍDA es de otro mesero y esta sesión no la puede cobrar (la misma regla que «Pagar»,
     * `TableOrderViewModel.readOnlyForPayment`). A «Cobrar mesa» se llega desde el plano, que pudo ser de antes de reasignarla.
     */
    val mesaDeOtro: String?
        get() = check?.takeIf { propiedad.isLockedForPayment(it.servedBy?.id) }?.let { cuenta ->
            val duena = cuenta.servedBy?.let { "${it.firstName} ${it.lastName}".trim() }.orEmpty().ifEmpty { "otro mesero" }
            "Mesa de $duena: tu puesto no puede cobrar mesas de otro mesero."
        }

    /**
     * hz:d9cc7052:D2: la cuenta leída ya no se cobra. Sólo se enseña: desde que la pantalla se relee sola con el aviso de otro aparato, los
     * botones se apagaban en $0.00 sin decir por qué.
     */
    val yaNoSeCobra: String?
        get() = check?.takeUnless { tableReleased }?.let { it.porQueSeCerro()?.let { motivo -> cobroQuedoEn ?: motivo } ?: if (it.cobrada()) CUENTA_YA_COBRADA else null }

    /**
     * Tarjeta = ONLINE por física (el procesador no soporta offline) Y la
     * orden debe existir de verdad en el server (mientras la sesión es
     * provisional no hay `orderId` real contra el cual cargar). Ninguna de
     * las dos condiciones es negociable — ver
     * `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §5.
     */
    val cardPaymentEnabled: Boolean get() = cardPaymentDisabledReason == null

    /**
     * hz:9a3fa1e1:D4 (N86 con el SERVIDOR colgado, 23-dic): una lectura sin respuesta tarda ~1 min en vencer. Si ya se sabe que no hay
     * conexión no se dice «Cargando…»: se dice desde ya por qué no se cobra ([efectivoBloqueadoPor]).
     */
    val esperaLaCuenta: Boolean get() = isLoading && isOnline && servidorContesta

    /**
     * hz:9a3fa1e1:D4 (N86 con internet lento, 23-dic): [pendienteSinSubir] como se lee en el pie. Tras un descuento salía ~3 s «Falta confirmar
     * el último cambio…» con «Reintentar» cuando la terminal ya la estaba leyendo: eso se dice sólo si esa lectura falla.
     */
    private val porQueEspera: String?
        get() = if (pendienteSinSubir == CUENTA_POR_CONFIRMAR && lecturasALaVista > 0) CUENTA_SE_ACTUALIZA else pendienteSinSubir

    /**
     * D90 (PAX, 16-nov): además, sin la cuenta leída la tarjeta espera. En «Cargando cuenta…» se veía habilitada, y con
     * [remaining] = `TableSession.total` (el TOTAL del plano, no lo que falta): un toque ahí podía cobrar de más.
     */
    val cardPaymentDisabledReason: String?
        get() = when {
            sinPermisoDeCobrar != null -> sinPermisoDeCobrar
            mesaDeOtro != null -> mesaDeOtro
            !isOnline || !letreroConInternet -> "Necesita conexión"
            separada -> ESPERA_LA_SEPARACION
            isProvisional -> "La mesa aún no se sincroniza"
            pendienteSinSubir != null -> porQueEspera
            cambiosEnCamino > 0 -> CUENTA_SE_ACTUALIZA
            check == null -> if (esperaLaCuenta) "Cargando la cuenta…" else NO_SE_PUDO_CARGAR
            else -> null
        }

    /** La cuenta sigue abierta salvo que ya se haya liberado la mesa — nunca un estado de error. */
    val checkStaysOpen: Boolean get() = !tableReleased

    /** D9: por qué los dos botones esperan tras un cobro con tarjeta; `null` si no esperan por eso. */
    val avisoDeSaldoPorConfirmar: String?
        get() = when {
            !saldoPorConfirmar -> null
            revisandoSaldo -> "Revisando cuánto queda por pagar después de la tarjeta…"
            else -> "No se pudo confirmar cuánto queda por pagar después de la tarjeta. Revisa la conexión y toca Reintentar."
        }

    /**
     * D86: por qué el EFECTIVO no se puede cobrar todavía; `null` = se puede. Antes, sin cuenta leída, «Cobrar» cobraba (o
     * enseñaba en $0) con `TableSession.total`, que es 0 en una mesa abierta con «Abrir mesa» y el TOTAL del plano (no el
     * saldo) en una abierta con «Ver cuenta».
     * - Mesa abierta sin red AQUÍ: sólo con su saldo sin red conocido (rondas propias menos efectivo propio).
     * - Mesa del SERVIDOR: sólo con la cuenta leída (si «Cobrar» la leyó con red y luego se fue, sigue cobrando como hoy).
     *   Sin ella y sin red, en gris: el piloto `MESAS_SIN_RED` (cobrar con la foto) todavía no está en la TPV.
     */
    val efectivoBloqueadoPor: String?
        get() = when {
            sinPermisoDeCobrar != null -> sinPermisoDeCobrar
            mesaDeOtro != null -> mesaDeOtro
            deshaciendo -> CUENTA_SE_ACTUALIZA
            isProvisional -> when (val saldo = saldoSinRed) {
                null -> "Calculando lo que debe la mesa…"
                is SaldoSinRed.EnGris -> saldo.motivo
                is SaldoSinRed.Conocido -> null
            }
            check != null -> porQueEspera ?: CUENTA_SE_ACTUALIZA.takeIf { cambiosEnCamino > 0 }
            esperaLaCuenta -> "Cargando la cuenta…"
            // Auditoría r2 #1 (hz:9a3fa1e1:D4): con un cobro propio sin subir se dice ESO; si no, se lo vuelven a pedir al cliente.
            pendienteSinSubir != null -> pendienteSinSubir
            !isOnline || !servidorContesta -> SIN_CUENTA_SIN_RED
            else -> "No se pudo cargar la cuenta: toca Reintentar."
        }

    /**
     * hz:f0b1dac7:D1: la cuenta leída del SERVIDOR es una regalada completa ([regaladaCompleta]) y no le falta nada. Se cierra con un
     * efectivo de $0.00, como en Mesas de ANDROID (`TableOrderViewModel`: «cobrar $0 es justo lo que la cierra»); el SERVIDOR sólo lo
     * acepta si el saldo de verdad es 0. Una abierta sin red aquí no: el cierre en $0.00 sólo se hace con red.
     */
    val cierraEnCero: Boolean
        get() = !isProvisional && remaining.signum() == 0 && check?.regaladaCompleta() == true

    /** hz:f0b1dac7:D1 (como ANDROID, `CUENTA_EN_CERO_SIN_RED`): el cierre en $0.00 espera a la red; `null` = se puede cerrar. */
    val cierreEnCeroEsperaPor: String?
        get() = if (!isOnline || !letreroConInternet || !servidorContesta) CUENTA_EN_CERO_SIN_RED else null

    /** D86: aviso de «Cobrar» en una mesa abierta sin red aquí (se cobra con lo que esta terminal le mandó). */
    val avisoSinRed: String?
        get() = when {
            !isProvisional || saldoSinRed !is SaldoSinRed.Conocido -> null
            !separada -> COBRO_CON_LO_DE_ESTA_TERMINAL
            isOnline && letreroConInternet -> SEPARADA_POR_CONFIRMAR
            else -> SEPARADA_SIN_RED
        }

    val error: String? get() = errorMessage
}

/** hz:3f9045b4:D3: el mismo texto que «Cobrar» cuando el cupón no se puede validar sin red. */
private const val CUPON_SIN_RED = "Sin conexión: el cupón necesita internet para validarse. Reintenta cuando vuelva la conexión."

/**
 * `TableCheckoutScreen` (Plan C, Task 8) — la costura hacia el pago. Pantalla
 * PROPIA de Mesas: NO importa nada de `features/checkout/` ni
 * `features/payment/`. Dos caminos de cobro — distintos en la EJECUCIÓN
 * (verificado contra el server, no asumido), pero ya NO en el resultado que
 * ve el mesero/cliente (propina, recibo, invitación a calificar sólo al
 * saldar — fix 2026-08-07 de la asimetría original):
 *
 * - **EFECTIVO**: [payCash] — SIEMPRE pasa por [TablesRepository.payCash],
 *   que encola un intent `PAY_CASH` (write-ahead) y lo intenta reproducir de
 *   inmediato. Funciona online Y offline; nunca crea una orden nueva; nunca
 *   se muestra como error cuando solo quedó "guardado" (regla de oro
 *   offline-first). Termina en [CashReceiptSummary] (recibo + invitación a
 *   calificar sólo si salda la cuenta) — ver [TableCheckoutScreen]'s
 *   `CashReceiptDialog`.
 * - **TARJETA**: [buildPaymentPayload] arma un [CardChargeRequest] — quien
 *   llama esta pantalla (`AppNavigation.kt`) es responsable de traducirlo a
 *   la ruta de pago EXISTENTE (`getPaymentRoute()`), este ViewModel nunca
 *   navega ni conoce esa ruta. Deshabilitado sin red — es un ESTADO
 *   ([TableCheckoutState.cardPaymentDisabledReason]), nunca un error; la
 *   cuenta se queda abierta ([TableCheckoutState.checkStaysOpen]).
 *
 * 🔴 **Por qué EFECTIVO NO navega literalmente a `getPaymentRoute()` como
 * TARJETA** (evaluado y descartado a propósito, no un olvido): el botón
 * "Efectivo" de esa pantalla (`MerchantSelectionContent.onStartCashPayment`
 * → `PaymentViewModel.processCashPayment`, ambos flavors) SÍ ofrece
 * propina+recibo+rating, pero graba el cobro con un mecanismo DISTINTO —
 * intenta el HTTP primero y solo encola en `PaymentQueueRepositoryImpl` si
 * ESE intento falla (`onFailure { paymentQueueRepository.enqueue(...) }`).
 * Eso NO es write-ahead: un crash entre el tap y la respuesta pierde el
 * cobro en silencio, sin fila en ningún outbox — justo lo que la regla dura
 * del founder prohíbe ("PAY_CASH carries an idempotencyKey; the server
 * dedupes on [venueId, idempotencyKey]... The outbox is write-ahead: the key
 * exists before the first attempt"). Enrutar EFECTIVO de Mesas por ahí
 * habría cambiado el mecanismo de cobro, no solo la pantalla. [payCash] se
 * queda como la única fuente de verdad del dinero; lo que se agregó aquí es
 * la experiencia que faltaba alrededor, sin tocar `features/payment/`.
 *
 * [onPaymentCompleted] es el único punto que mueve [TableCheckoutState.remaining]
 * y decide si la mesa se libera sola — [payCash] lo llama tras un cobro
 * exitoso/encolado; el cargo con TARJETA no lo llama nunca porque control
 * sale de esta pantalla al navegar a "Cobrar" — quien reconcilia ese caso es
 * `AppNavigation.kt` al volver de un pago completado (ver su KDoc de
 * wiring). Público (no privado) para que el test del plan lo ejercite
 * directo, tal como ya hace `TableOrderViewModel.roundsSentToKitchen` con
 * funciones puras equivalentes.
 */
@HiltViewModel
class TableCheckoutViewModel @Inject constructor(
    private val repository: TablesRepository,
    val tableSession: TableSession,
    private val tableSyncCoordinator: TableSyncCoordinator,
    private val networkMonitor: NetworkMonitor,
    private val deviceInfoManager: DeviceInfoManager,
    /** D86: saldo sin red de una mesa que esta terminal abrió sin red. */
    private val saldoDeMesaSinRed: SaldoDeMesaSinRed,
    /** D90: el estado que pinta el letrero «Sin internet». */
    private val connectionStateManager: ConnectionStateManager,
    /** D9 (Codex r1 de la unión): dinero de TARJETA de esta cuenta que el SERVIDOR todavía no confirma. */
    private val dineroDeTarjeta: DineroDeTarjetaDeLaCuenta,
    /** hz:f0b1dac7:D1 (Codex r4 #3): el cierre en $0.00 en vivo sólo con la caja abierta y confirmada por el SERVIDOR. */
    private val shiftRepository: ShiftRepository,
    /** hz:d9cc7052:D2: otro aparato cambió ESTA cuenta con «Cobrar mesa» abierta. */
    private val socketManager: SocketManager,
    private val separarCuenta: SepararCuenta,
) : ViewModel() {

    private val _state = MutableStateFlow(TableCheckoutState())
    val state: StateFlow<TableCheckoutState> = _state.asStateFlow()

    private val venueId: String? get() = deviceInfoManager.getVenueId()

    /**
     * D9 (encargo 49276c): sube al entregar una tarjeta a «Cobrar» y otra vez cuando la pantalla vuelve al frente tras
     * esa entrega. Una lectura de la cuenta sólo se aplica si la marca no cambió entre que salió y que llegó: una que
     * salió antes de la entrega, o mientras «Cobrar» seguía abierto y llega ya de vuelta, trae un saldo viejo (Codex r2).
     */
    private var marcaDeSaldo = 0L

    /**
     * D9 (encargo 49276c, Codex r2): la pantalla ya volvió al frente después de la última entrega a «Cobrar». Sólo una
     * lectura que EMPEZÓ con esto en `true` confirma el saldo: una que empieza mientras «Cobrar» sigue abierto (p. ej. la
     * que sigue a «Quitar descuento») llega antes de que la tarjeta cobre y su saldo ya no vale al volver.
     */
    private var alFrenteDesdeLaEntrega = true

    /**
     * D86 (Codex r5): una sola fila para leer la cuenta, calcular el saldo sin red y cobrar en efectivo. Así una lectura nunca
     * se cruza con un cobro (ni la que salió antes ni la que nace durante él): la que espera turno ve el resultado del cobro.
     */
    private val fila = Mutex()

    // D86 (Codex r3): estos campos van ANTES de `init`: Kotlin inicializa en el orden del texto, y `init` ya lanza la primera
    // lectura; declarados después, se reiniciaban a media lectura y la primera respuesta se tiraba («Cargando cuenta…» sin fin).
    /** D86 (Codex r2 #1): cuántas lecturas de la cuenta y cuántos cobros en efectivo han empezado (para tirar lecturas viejas). */
    private var lecturasIniciadas = 0L
    /** hz:80ad6cb1:D2: el sello ([SaldoDeMesaSinRed.sello]) con que salió la lectura de la cuenta que se ve. */
    private var selloDeLaCuenta = 0L

    /** hz:80ad6cb1:D2 (Codex c-plan-b #2): la lectura que hizo [cuentaCambioAntesDeCobrar] en este toque (sólo dentro de la [fila]); `null` = no llegó. */
    private var lecturaAlCobrar: OrderDetail? = null

    /** hz:80ad6cb1:D2 (Codex c-r4 #2): el sello que se tomó justo antes de pedir [lecturaAlCobrar]. */
    private var selloAlCobrar: Long = 0L

    /** hz:80ad6cb1:D2 (dirección A): el dinero propio de la cuenta justo antes de [lecturaAlCobrar] ([fotoDelDinero]); sólo «Tarjeta». */
    private var fotoAlCobrar: Map<String, DineroPropio>? = null

    /** hz:80ad6cb1:D2 (paso C): [marcaDeSaldo] cuando se pintó la cuenta que se ve; si cambió, desde entonces salió una tarjeta. */
    private var marcaDeLaCuenta = 0L

    private var cobrosIniciados = 0L

    /**
     * hz:f0b1dac7:D1: el cierre en $0.00 que salió sin respuesta, con los renglones que llevaba. El reintento sobre la MISMA cuenta abierta
     * lleva la misma llave; si la cuenta cambió, se anuló o ya aparece cerrada, se tira (Codex r5 #1/#2).
     */
    private data class CierreSinRespuesta(val orderId: String, val llave: String, val renglones: List<Pair<String, Int>>?)
    private var cierreSinRespuesta: CierreSinRespuesta? = null

    /** D86 (Codex r1 #1): la sesión se promovió durante un cobro en efectivo: se aplica al terminarlo. */
    private var promocionPendiente = false

    /** D86 (Codex r1 #1): una lectura de la cuenta llegó durante un cobro en efectivo y se tiró: se repite al terminarlo. */
    private var releerAlTerminarElCobro = false

    /** D86 (Codex r1 #4): la relectura periódica mientras hay algo propio sin subir. */
    private var relectura: kotlinx.coroutines.Job? = null

    /** hz:2c97a6ba:D2: otro aparato cambió ESTA cuenta. La oye la pregunta «¿Confirmas $X en efectivo?» (`PuertaDelLector.laCuentaCambio`). */
    val cambiosDeLaCuenta: Flow<Unit> = flow {
        socketManager.events.collect { aviso -> if (tableSession.current()?.let(aviso::cambiaLaCuentaDe) == true) emit(Unit) }
    }

    /**
     * Todas las lecturas de la cuenta de [cargar], en camino o formadas en la [fila]. Los botones de cobrar sólo se prenden cuando ninguna
     * hace falta, y cada cobro lee la cuenta él mismo: al tocarlos se cancelan ([soltarLecturas]). Así el efectivo no espera para
     * guardarse detrás de una que se colgó con la red lenta (D49; hz:80ad6cb1:D2 Codex c-r4 #7; hz:d9cc7052:D2 Codex r3 #1, r4 y r5).
     */
    private val lecturas = kotlinx.coroutines.SupervisorJob(viewModelScope.coroutineContext[kotlinx.coroutines.Job])

    /** Lo primero de todo toque que cobra. `true` = había una lectura viva: se vuelve a pedir al terminar. */
    private fun soltarLecturas(): Boolean {
        val habia = lecturas.children.any { it.isActive }
        lecturas.children.forEach { it.cancel() }
        return habia
    }

    /** D86 (Codex r4): sólo el cálculo más nuevo del saldo sin red se aplica. */
    private var calculosDeSaldo = 0L

    /** D86: relecturas automáticas seguidas sin desbloquearse; con el tope, espera «Reintentar» o a que vuelva la red. */
    private var relecturasSeguidas = 0


    init {
        // Entrar a checkout marca la sesión como PAYING (el carrito de
        // TableOrderScreen deja de escribir contra ella mientras se cobra) —
        // NUNCA se queda así al salir sin completar, ver KDoc de onExit().
        tableSession.current()?.let { session ->
            if (session.mode != TableSession.Mode.PAYING) {
                tableSession.start(session.copy(mode = TableSession.Mode.PAYING))
            }
        }
        val provisional = tableSession.current()?.isProvisional ?: false
        _state.update {
            it.copy(
                // D86: una mesa abierta sin red aquí NUNCA arranca con `TableSession.total` (0 o un total viejo): espera su saldo.
                remaining = if (provisional) BigDecimal.ZERO else tableSession.current()?.total ?: BigDecimal.ZERO,
                isProvisional = provisional,
                isOnline = networkMonitor.isConnected(),
            )
        }
        tableSession.tomarAviso()?.let { aviso -> _state.update { it.copy(notice = aviso) } }
        // hz:d0449812:D1: de vuelta de una tarjeta esta pantalla nace de nuevo: sigue en «Partes iguales» con los que faltan.
        tableSession.current()?.partes?.let { partes -> _state.update { it.conPartesQueFaltan(partes.faltan) } }
        viewModelScope.launch {
            connectionStateManager.connectionState.collect { conexion ->
                val volvioAContestar = conexion.contestaElServidor && !_state.value.servidorContesta
                _state.update { it.copy(letreroConInternet = conexion.hasInternet, servidorContesta = conexion.contestaElServidor) }
                // hz:d9cc7052:D2 (N86, 16-dic): el Wi‑Fi avisa antes de que el SERVIDOR conteste; si esa única lectura fallaba, la
                // pantalla se quedaba sin cuenta hasta «Reintentar».
                if (volvioAContestar) releerAlVolver()
            }
        }
        viewModelScope.launch {
            repository.ownership.collect { propiedad -> _state.update { it.copy(propiedad = propiedad) } }
        }
        viewModelScope.launch {
            // hz:d9cc7052:D2 (Codex plan r1 #7): otro aparato cambió ESTA cuenta: se relee sola, como «Ver cuenta» (hz:163ad26c:D1). Con una
            // tarjeta entregada no: se relee al volver al frente ([alVolverAlFrente]).
            var relecturaPorAviso: kotlinx.coroutines.Job? = null
            socketManager.events.collect { aviso ->
                val actual = tableSession.current()
                if (actual == null || actual.isProvisional || !aviso.cambiaLaCuentaDe(actual)) return@collect
                relecturaPorAviso?.cancel()
                relecturaPorAviso = launch {
                    kotlinx.coroutines.delay(RELECTURA_POR_AVISO_MS)
                    if (!_state.value.isHandingOffToCard && !_state.value.saldoPorConfirmar) cargar(reproducir = false)
                }
            }
        }
        viewModelScope.launch {
            networkMonitor.networkStateFlow.collect { info ->
                val volvio = info.isConnected && !_state.value.isOnline
                onConnectivityChanged(info.isConnected)
                // D86: volvió la red sin cuenta leída, o con algo propio sin subir (mesa del SERVIDOR): se lee sola. En una mesa
                // abierta sin red aquí, cualquier cambio de red vuelve a calcular su saldo de la cola (Codex r2 #2: un rechazo
                // de su apertura la deja en gris).
                if (volvio) {
                    releerAlVolver()
                } else if (_state.value.isProvisional) {
                    tableSession.current()?.takeIf { it.isProvisional }?.let { calcularSaldoSinRed(it) }
                }
            }
        }
        viewModelScope.launch {
            // D86: el ACK de OPEN_TABLE promueve la sesión a media pantalla: la cuenta ya existe en el SERVIDOR y desde ahí manda
            // su cheque (con el efectivo propio ya sumado, porque la cola sube en orden), no el saldo sin red.
            var antes = tableSession.current()
            tableSession.active.collect { ahora ->
                val previa = antes
                val promovida = previa != null && previa.isProvisional && ahora != null && !ahora.isProvisional && previa.tableId == ahora.tableId
                antes = ahora
                if (promovida && _state.value.isProvisional) {
                    // D86 (Codex r1 #1): con un cobro en curso no se toca el saldo: se aplica al terminar ese cobro.
                    if (_state.value.isProcessingCash) promocionPendiente = true else aplicarPromocion()
                }
            }
        }
        venueId?.let { vId ->
            viewModelScope.launch {
                // D86 (Codex r7 H3): cada cambio de la cola recalcula: el saldo sin red de una mesa provisional (un rechazo la
                // deja en gris) o la cuenta del SERVIDOR que esperaba a que algo propio subiera.
                saldoDeMesaSinRed.cambiosDeLaCola(vId).collect {
                    val actual = tableSession.current() ?: return@collect
                    // r8: sin condiciones y sin reproducir la cola (ver `cargar`).
                    if (actual.isProvisional && _state.value.isProvisional) {
                        calcularSaldoSinRed(actual)
                    } else if (!actual.isProvisional) {
                        cargar(reproducir = false)
                    }
                }
            }
        }
        // D86: después de los colectores: si la carga promueve la sesión en el acto (apertura ya confirmada), alguien la ve.
        loadCheck()
    }

    /** Carga (o recarga) el cheque desde el server — mismo criterio que `TableOrderViewModel.loadCheck`. */
    fun loadCheck() {
        cargar(reproducir = true)
    }

    /** hz:9a3fa1e1:D4: [loadCheck] con el mesero esperándola: mientras va en camino, el pie trae la ruedita en vez de «Reintentar». */
    private fun leerALaVista() {
        val lectura = cargar(reproducir = true) ?: return
        _state.update { it.copy(lecturasALaVista = it.lecturasALaVista + 1) }
        lectura.invokeOnCompletion { _state.update { it.copy(lecturasALaVista = it.lecturasALaVista - 1) } }
    }

    /** D86 (Codex r8 R1): con [reproducir] en `false` sólo lee, sin reproducir la cola (la del aviso de la cola). `null` = no hay qué leer. */
    private fun cargar(reproducir: Boolean): Job? {
        val session = tableSession.current() ?: return null
        if (session.isProvisional) {
            // La orden aún no existe en el server — nada que cargar todavía.
            // cardPaymentEnabled ya queda en false por isProvisional; EFECTIVO
            // sigue disponible (PAY_CASH resuelve por localOrderId) con el saldo sin red (D86).
            _state.update { it.copy(isLoading = false) }
            calcularSaldoSinRed(session)
            return if (reproducir) preguntarPorLaSeparacion(session) else null
        }
        val vId = venueId ?: run {
            _state.update { it.copy(isLoading = false, errorMessage = SIN_SUCURSAL) }
            return null
        }
        val marcaDeEntrega = marcaDeSaldo
        val confirmaElSaldo = alFrenteDesdeLaEntrega
        // D49 (Codex r2 #3): una lectura de una sesión que el cajero ya dejó no escribe en la que quedó activa.
        val epocaDeLaLectura = tableSession.epoch
        return viewModelScope.launch(lecturas) {
            // D9 (encargo 49276c): tras una tarjeta, la lectura que sale con la pantalla ya de vuelta dice «Revisando…» desde
            // que se pide, aunque espere turno en la fila detrás de otra lectura (D86); no «No se pudo confirmar».
            if (confirmaElSaldo) _state.update { it.copy(revisandoSaldo = it.revisandoSaldo || it.saldoPorConfirmar) }
            // D86 (Codex r5): leer la cuenta, calcular el saldo y cobrar van EN FILA, nunca a la vez.
            fila.withLock {
            // D86 (Codex r2 #1): sólo la lectura más nueva, y sólo si ningún cobro empezó mientras viajaba, cambia el saldo.
            val miLectura = ++lecturasIniciadas
            val cobrosAlSalir = cobrosIniciados
            // hz:14c40593:D5: con algo separado de ella en la cola, lo que debe sale de la cola: la lectura todavía trae lo que se fue.
            val separada = repository.esperaSuSeparacion(vId, session.orderId)
            if (separada) pintarElSaldoDeLaCola(vId, session)
            else _state.update { it.copy(isLoading = it.check == null && relecturasSeguidas == 0) }
            // Sin conexión, la subida y la lectura de abajo tardan en vencer: un cobro propio sin subir se dice desde ya (auditoría r2 #1).
            if (_state.value.let { it.check == null && it.isLoading && !it.esperaLaCuenta }) {
                val propio = pendienteDeSubirSeguro(vId, session)
                _state.update { it.copy(pendienteSinSubir = propio) }
            }
            if (reproducir) {
                // Aparte: un cobro cancela la lectura que espera aquí, no la subida que ya va en camino (tiene su propio candado).
                viewModelScope.launch {
                    try {
                        tableSyncCoordinator.replay(vId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "⚠️ [TableCheckout] replay() del outbox falló antes de cargar la cuenta")
                    }
                }.join()
            }
            if (separada && repository.esperaSuSeparacion(vId, session.orderId)) {
                if (reproducir) pintarElSaldoDeLaCola(vId, session)
                programarRelectura()
                return@withLock
            }
            // Ya subió: desde aquí manda el SERVIDOR.
            if (_state.value.isProvisional) {
                _state.update { it.copy(isProvisional = false, saldoSinRed = null, separable = null, remaining = BigDecimal.ZERO, isLoading = true) }
            }

            // D86 (Codex r0 #1, r1 #3): lo que esta terminal todavía no sube de esta cuenta no está en el saldo que lee el
            // SERVIDOR. Se revisa ANTES y DESPUÉS de leer: si no había nada propio pendiente antes, todo lo propio ya confirmado
            // está en esa lectura; si algo propio estaba pendiente en cualquiera de los dos momentos, la lectura no se usa
            // para cobrar (ni efectivo ni tarjeta) y se vuelve a leer sola hasta que suba.
            val pendienteAntes = pendienteDeSubirSeguro(vId, session)
            // hz:80ad6cb1:D2: el sello de esta lectura, justo antes de pedirla (ver [SaldoDeMesaSinRed.efectivoPorConfirmar]).
            val sello = saldoDeMesaSinRed.sello()
            val leida = repository.getOrder(vId, session.orderId)
            // hz:80ad6cb1:D2 (Codex b-r5 #1 y #2): el renglón se saca ANTES de la segunda revisión, así un efectivo que el renglón vio en
            // la cola también lo ve el bloqueo; y si la cola no se pudo leer para el renglón, no se sabe qué falta: en gris.
            val porConfirmar = leida.getOrNull()?.let { efectivoPorConfirmarSeguro(vId, session, sello, it) }
            val quedoEn = leida.getOrNull()?.takeIf { it.anulada() }?.let { cobroEnOtraCuentaSeguro(vId, session.orderId, it.juntadaCon) }
            val pendiente = if (leida.isSuccess) {
                pendienteAntes ?: pendienteDeSubirSeguro(vId, session, leida.getOrNull())
                    ?: SALDO_NO_RECUPERADO.takeIf { porConfirmar == null }
            } else {
                null
            }
            // hz:80ad6cb1:D2 (paso C): sin lectura nueva, la cuenta que ya se ve se queda, y su efectivo por confirmar y lo que falta se
            // vuelven a sacar JUNTOS contra ESA cuenta (el efectivo que subió, el que rechazaron). La cuenta sólo la escriben esta lectura y
            // [cuentaCambioAntesDeCobrar], las dos dentro de la [fila]: nadie la cambia mientras tanto. No se aplica si desde que se pintó
            // salió una tarjeta (el renglón no sabe de ella; la que regresa ya espera la relectura, D9) ni si la cola no se pudo leer (Codex
            // b-r5 #1: cero borraba el abono). Sólo con la tarjeta del SERVIDOR nuevo: con uno viejo se queda lo de antes.
            val laQueSeVe = if (leida.isFailure && marcaDeLaCuenta == marcaDeSaldo && tableSession.epoch == epocaDeLaLectura) {
                val sello = selloDeLaCuenta
                _state.value.check?.takeIf { it.tarjeta != null }?.let { c ->
                    efectivoPorConfirmarSeguro(vId, session, sello, c)?.let { enLaVista ->
                        enLaVista to (saldoDeLaCuenta(c) - enLaVista).max(BigDecimal.ZERO)
                    }
                }
            } else {
                null
            }
            // hz:80ad6cb1:D2 (Codex b-r6 #1): lo que el renglón vio en la cola también lo ve el bloqueo, aunque la lectura haya fallado.
            val pendienteTrasFallar = if (leida.isFailure) pendienteDeSubirSeguro(vId, session) else null
            leida.fold(
                onSuccess = { detail ->
                    if (miLectura != lecturasIniciadas) {
                        // D86 (Codex r2 #1): salió otra lectura después de ésta: la nueva manda.
                        return@fold
                    }
                    if (marcaDeEntrega != marcaDeSaldo) {
                        // D9: salió antes de entregar una tarjeta, o mientras «Cobrar» seguía abierto — su saldo puede
                        // ser el de antes del abono. No se aplica; la lectura de la pantalla ya de vuelta sí vale.
                        _state.update { it.copy(isLoading = false) }
                        return@fold
                    }
                    if (_state.value.isProcessingCash || cobrosIniciados != cobrosAlSalir) {
                        // D86 (Codex r1 #1, r2 #1): un cobro en efectivo empezó mientras esta lectura viajaba: su saldo puede ser
                        // de ANTES de ese cobro. Se tira y se vuelve a leer al terminar el cobro (o ya, si ya terminó).
                        _state.update { it.copy(isLoading = false) }
                        if (_state.value.isProcessingCash) releerAlTerminarElCobro = true else loadCheck()
                        return@fold
                    }
                    if (tableSession.epoch != epocaDeLaLectura) {
                        _state.update { it.copy(isLoading = false) }
                        return@fold
                    }
                    tableSession.updateVersion(detail.version)
                    if (pendiente == null) seguirLaMesaDelServidor(vId, session, detail)
                    // D49 (Codex r2 #1): una cuenta anulada (o ya cobrada) no debe nada aunque el SERVIDOR conserve sus importes.
                    // hz:80ad6cb1:D2: lo que falta = lo que dice el SERVIDOR − el efectivo propio que todavía no cuenta (mientras haya, el
                    // cobro ya espera por [pendiente]).
                    val freshRemaining = (saldoDeLaCuenta(detail) - (porConfirmar ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
                    selloDeLaCuenta = sello
                    marcaDeLaCuenta = marcaDeSaldo
                    // Con algo propio sin subir, la lectura todavía no trae todo lo de aquí: las partes esperan a la siguiente.
                    if (pendiente == null) revisarLasPartes(detail.cobradoSinPropina() + (porConfirmar ?: BigDecimal.ZERO), detail)
                    tableSession.updateTotal(freshRemaining)
                    // hz:9a3fa1e1:D4: la tarjeta entregada ya entró: su monto era de esa persona, la siguiente escribe el suyo.
                    val yaCobrado = entrega?.solicitud?.amount
                        ?.takeIf { confirmaElSaldo && _state.value.saldoPorConfirmar && freshRemaining < _state.value.remaining }
                    _state.update {
                        it.copy(
                            isLoading = false,
                            customAmountInput = it.customAmountInput
                                .takeUnless { monto -> yaCobrado != null && monto.trim().toBigDecimalOrNull()?.compareTo(yaCobrado) == 0 }
                                .orEmpty(),
                            check = detail,
                            cobroQuedoEn = quedoEn,
                            selectedItemIds = it.selectedItemIds intersect detail.renglonesPorCobrar(),
                            remaining = freshRemaining,
                            // hz:0e9fdf20:D12: sólo el suyo; el «no» de un descuento tocado mientras esta lectura viajaba se queda hasta que se lee.
                            errorMessage = it.errorMessage.takeUnless { error -> error == NO_SE_PUDO_CARGAR || error == SIN_SUCURSAL },
                            pendienteSinSubir = pendiente,
                            efectivoPorConfirmar = porConfirmar ?: BigDecimal.ZERO,
                            // D9: sólo una lectura que empezó con la pantalla ya de vuelta confirma (Codex r2).
                            saldoPorConfirmar = it.saldoPorConfirmar && !confirmaElSaldo,
                            revisandoSaldo = if (confirmaElSaldo) false else it.revisandoSaldo,
                        )
                    }
                    // hz:f0b1dac7:D1 (Codex r5 #1/#2): con un cierre en $0.00 sin respuesta, una relectura sola dice en qué quedó.
                    revisarCierreSinRespuesta(session.orderId, detail)
                    revisarSiSeSepara(vId, session)
                    // D86 (Codex r1 #4): con algo propio sin subir, se vuelve a leer sola hasta que suba (no se queda trabada).
                    if (pendiente != null) {
                        programarRelectura()
                    } else {
                        relectura?.cancel()
                        relecturasSeguidas = 0
                    }
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    var restanteAplicado: BigDecimal? = null
                    _state.update { current ->
                        restanteAplicado = null // `update` puede repetir el bloque: sólo cuenta la vuelta que se guardó
                        // D9: tras una tarjeta, el aviso pasa de «Revisando…» a «No se pudo confirmar…» y los botones
                        // siguen esperando (sólo si es la lectura vigente; una vieja, o una que ya relevó otra más nueva, no
                        // toca el aviso).
                        val vigente = miLectura == lecturasIniciadas && marcaDeEntrega == marcaDeSaldo && confirmaElSaldo
                        val revisando = if (vigente) false else current.revisandoSaldo
                        // Offline-first de lectura: si ya había un cheque cargado, se
                        // sigue mostrando — nunca se tapa una pantalla que funcionaba.
                        if (current.check != null) {
                            // hz:80ad6cb1:D2: la cuenta de antes se queda, con su efectivo por confirmar y lo que falta ([laQueSeVe]),
                            // salvo que mientras se calculaba saliera una tarjeta (su regreso ya bajó lo que falta, [onPaymentCompleted]).
                            // Codex b-r3 #1: lo propio sin subir que se vio al salir esta lectura también frena la tarjeta.
                            val vigenteAun = miLectura == lecturasIniciadas
                            val aplicable = laQueSeVe?.takeIf { marcaDeLaCuenta == marcaDeSaldo }
                            restanteAplicado = aplicable?.second
                            current.copy(
                                isLoading = false,
                                revisandoSaldo = revisando,
                                pendienteSinSubir = if (vigenteAun) {
                                    pendienteAntes ?: pendienteTrasFallar ?: current.pendienteSinSubir
                                } else {
                                    current.pendienteSinSubir
                                },
                                efectivoPorConfirmar = aplicable?.first ?: current.efectivoPorConfirmar,
                                remaining = aplicable?.second ?: current.remaining,
                            )
                        } else {
                            // D90 (PAX, 16-nov, caso 6 del D86): sin cuenta y con un cobro propio sin subir, la pantalla dice ESO
                            // (no sólo «no se pudo cargar») y se relee sola hasta que suba. El efectivo ya espera por la cuenta.
                            current.copy(
                                isLoading = false,
                                revisandoSaldo = revisando,
                                // Los reintentos solos no repiten el aviso: el pie ya lo dice.
                                errorMessage = if (relecturasSeguidas == 0) NO_SE_PUDO_CARGAR else current.errorMessage,
                                pendienteSinSubir = pendienteAntes ?: current.pendienteSinSubir,
                            )
                        }
                    }
                    restanteAplicado?.let(tableSession::updateTotal)
                    // D86 (Codex r2 #3): una cuenta bloqueada por algo propio sin subir se sigue releyendo aunque una lectura falle.
                    // hz:d9cc7052:D2 (Codex r3 #5): y sin cuenta leída, mientras el SERVIDOR conteste; si no, la despierta [releerAlVolver].
                    val s = _state.value
                    val sinCuenta = s.check == null && s.isOnline && s.servidorContesta
                    if (miLectura == lecturasIniciadas && (s.pendienteSinSubir != null || sinCuenta)) programarRelectura()
                },
            )
        }
        }
    }

    /**
     * H41: «El cobro quedó en la cuenta #…». El acuse del efectivo dice en cuál; la tarjeta no, pero el SERVIDOR no junta una cuenta con pagos:
     * si ya se registró, fue en la otra. Sin poder leerlo aquí, sale el motivo de siempre.
     */
    private suspend fun cobroEnOtraCuentaSeguro(venueId: String, orderId: String, con: JuntadaCon?): String? = try {
        val folio = saldoDeMesaSinRed.cobroEnOtraCuenta(venueId, orderId)?.let { it.orderNumber.orEmpty() }
            ?: con?.orderNumber?.takeIf { dineroDeTarjeta.yaSeRegistro(orderId) }
        folio?.let(::textoDeCobroEnOtraCuenta)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableCheckout] No se pudo revisar en qué cuenta quedó el cobro")
        null
    }

    /**
     * D86: el saldo de la mesa abierta sin red aquí, de la cola ([SaldoDeMesaSinRed]). Conocido = se cobra con él;
     * en gris = el efectivo espera con su razón. Sólo se aplica si la sesión sigue siendo esa misma cuenta provisional.
     */
    private fun calcularSaldoSinRed(session: TableSession.Active) {
        val vId = venueId ?: return
        // D86 (Codex r5): leer la cuenta, calcular el saldo y cobrar van EN FILA, nunca a la vez.
        viewModelScope.launch { fila.withLock { pintarElSaldoDeLaCola(vId, session) } }
    }

    /** Lo de [calcularSaldoSinRed], dentro de la [fila]. También para la original de una separación que no ha subido (hz:14c40593:D5). */
    private suspend fun pintarElSaldoDeLaCola(vId: String, session: TableSession.Active) {
        val cobrosAlSalir = cobrosIniciados
        val miCalculo = ++calculosDeSaldo
        val saldo = try {
            // D86 (Codex r0 #2): la apertura ya confirmada por otro camino promueve la sesión (y el colector relee la cuenta).
            if (promoverSiYaSeConfirmo(vId, session)) return
            saldoDeLaCola(vId, session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [TableCheckout] No se pudo leer la cola para el saldo sin red")
            SaldoSinRed.EnGris(SALDO_NO_RECUPERADO)
        }
        val actual = tableSession.current()
        if (actual == null || actual.orderId != session.orderId || actual.isProvisional != session.isProvisional) return
        // La apertura ya se confirmó y la pantalla ya va por la cuenta del SERVIDOR.
        if (session.isProvisional && !_state.value.isProvisional) return
        // D86 (Codex r2 #1): un cobro empezó mientras se calculaba: este saldo puede ser de antes de él (el cobro lo vuelve a
        // revisar al cobrar y [onPaymentCompleted] descuenta lo suyo).
        if (_state.value.isProcessingCash || cobrosIniciados != cobrosAlSalir || miCalculo != calculosDeSaldo) return
        val restante = (saldo as? SaldoSinRed.Conocido)?.porPagar ?: BigDecimal.ZERO
        if (saldo is SaldoSinRed.Conocido) revisarLasPartes(saldo.cobrado)
        tableSession.updateTotal(restante)
        _state.update {
            it.copy(
                isProvisional = true, check = null, isLoading = false, pendienteSinSubir = null, efectivoPorConfirmar = BigDecimal.ZERO,
                saldoSinRed = saldo, remaining = restante,
            )
        }
        revisarSiSeSepara(vId, session)
    }

    /** Una que se separó puede ser de otro mesero ([TableCheckoutState.mesaDeOtro] sale de la lectura, que aquí no hay). */
    private suspend fun saldoDeLaCola(venueId: String, session: TableSession.Active): SaldoSinRed =
        if (repository.ownership.value.isLockedForPayment(session.meseroId)) {
            SaldoSinRed.EnGris("Mesa de ${session.mesero?.ifBlank { null } ?: "otro mesero"}: tu puesto no puede cobrar mesas de otro mesero.")
        } else {
            saldoDeMesaSinRed.saldo(venueId, session.orderId)
        }

    /**
     * hz:14c40593:D5 (r1·3): la cuenta nueva abrió antes de que el SERVIDOR contestara: se le pregunta otra vez por su separación, con la misma
     * espera de la hoja. Va con las [lecturas]: un cobro en efectivo no la espera. Contesta la cola ([promoverSiYaSeConfirmo]); si el SERVIDOR
     * la sigue haciendo (r2·3) eso no cambia la cola y nadie avisaría: se vuelve a preguntar solo.
     */
    private fun preguntarPorLaSeparacion(session: TableSession.Active): Job? {
        val vId = venueId?.takeIf { _state.value.isOnline } ?: return null
        return viewModelScope.launch(lecturas) {
            if (!fila.withLock { separarCuenta.preguntar(vId, session) }) return@launch
            calcularSaldoSinRed(session)
            programarRelectura()
        }
    }

    /**
     * hz:14c40593:D5: con nada propio sin subir, la mesa que dice el SERVIDOR manda, como en «Ver cuenta». Si la que se separó se movió, al
     * deshacer la sesión seguía en la mesa de ella: la pantalla decía otra mesa y al terminar de cobrar se liberaba ésa. El número y el
     * área los confirma el plano: en la barra `tableName` es el nombre de la cuenta.
     */
    private fun seguirLaMesaDelServidor(vId: String, leida: TableSession.Active, detail: OrderDetail) {
        val mesa = detail.tableId?.takeIf { it != leida.tableId } ?: return
        val numero = detail.tableName?.removePrefix("Mesa ")?.takeIf { it.isNotBlank() }
        if (!tableSession.cambiarDeMesa(leida.orderId, leida.tableId, mesa, numero, areaName = null)) return
        viewModelScope.launch {
            val delPlano = repository.getTables(vId).getOrNull()?.firstOrNull { it.id == mesa } ?: return@launch
            tableSession.cambiarDeMesa(leida.orderId, mesa, mesa, delPlano.number, delPlano.areaName)
        }
    }

    /** La cuenta ya existe en el SERVIDOR (ACK de OPEN_TABLE): desde aquí manda su cheque, no el saldo sin red. */
    private fun aplicarPromocion() {
        promocionPendiente = false
        _state.update { it.copy(isProvisional = false, saldoSinRed = null, remaining = BigDecimal.ZERO, isLoading = true) }
        loadCheck()
    }

    /** Al terminar un cobro en efectivo: lo que se pospuso durante él (Codex r1 #1). */
    private fun alTerminarElCobro() {
        if (tableSession.current() == null) {
            promocionPendiente = false
            releerAlTerminarElCobro = false
            return
        }
        when {
            promocionPendiente -> {
                releerAlTerminarElCobro = false
                aplicarPromocion()
            }
            releerAlTerminarElCobro -> {
                releerAlTerminarElCobro = false
                loadCheck()
            }
        }
    }

    /**
     * D92: se mandó un cambio de dinero a esta cuenta (descuento o cargo) y pudo aplicarse en el SERVIDOR aunque la respuesta
     * no llegara: la cuenta en pantalla ya no es de fiar. Ni efectivo ni tarjeta hasta que una lectura que salga DESPUÉS lo
     * confirme; las que ya viajaban se descartan. [releerYa] en éxito; tras un fallo, a los [RELECTURA_MS] (deja ver el aviso).
     * También tras un «no» del SERVIDOR (Codex r1 P1): puede ser el reenvío automático de OkHttp de un cambio que sí pasó
     * («ese descuento ya no está»).
     */
    private fun cuentaPorConfirmar(releerYa: Boolean) {
        lecturasIniciadas++
        relecturasSeguidas = 0
        _state.update { it.copy(pendienteSinSubir = it.pendienteSinSubir ?: CUENTA_POR_CONFIRMAR) }
        if (releerYa) leerALaVista() else programarRelectura()
    }

    /** D92: un descuento o cargo sale al SERVIDOR / ya regresó: mientras va en camino, ni efectivo ni tarjeta. */
    private fun empiezaUnCambio() = _state.update { it.copy(cambiosEnCamino = it.cambiosEnCamino + 1) }
    private fun terminaUnCambio() = _state.update { it.copy(cambiosEnCamino = (it.cambiosEnCamino - 1).coerceAtLeast(0)) }

    /** D92: con un cobro en curso no se cambia la cuenta (el cobro ya salió con el importe de antes). */
    private fun cobroEnCurso(): Boolean = _state.value.isProcessingCash || _state.value.isHandingOffToCard

    /**
     * hz:14c40593:D17: la única puerta de lo que cambia el importe de la cuenta desde «Cobrar»; uno nuevo entra por aquí. Con un cobro de esta
     * terminal que el SERVIDOR no conoce, el [cambio] no sale. [enCurso] lo apaga el cambio al terminar.
     */
    private fun cambiarElImporte(enCurso: MutableStateFlow<Boolean>, cambio: suspend (venueId: String, orderId: String) -> Unit) {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        if (cobroEnCurso()) return // D92
        if (enCurso.value) return

        enCurso.value = true
        empiezaUnCambio()
        viewModelScope.launch {
            val conCobro = separarCuenta.cobroPorSubir(vId, session, _state.value.check) ?: return@launch cambio(vId, session.orderId)
            enCurso.value = false
            terminaUnCambio()
            _state.update { it.copy(errorMessage = conCobro, pendienteSinSubir = it.pendienteSinSubir ?: CUENTA_SE_ACTUALIZA) }
            relecturasSeguidas = 0
            programarRelectura()
        }
    }

    private fun programarRelectura() {
        if (relectura?.isActive == true) return
        if (relecturasSeguidas >= MAX_RELECTURAS) return
        relecturasSeguidas++
        relectura = viewModelScope.launch {
            kotlinx.coroutines.delay(RELECTURA_MS)
            relectura = null
            val s = _state.value
            // hz:d9cc7052:D2 (Codex r6 #1): sin nada propio por subir sólo lee; la subida de otra mesa retenía el recibo del efectivo.
            if ((s.pendienteSinSubir != null || s.check == null) && !s.isProcessingCash) {
                cargar(reproducir = s.pendienteSinSubir != null || s.isProvisional)
            }
        }
    }

    /**
     * D86 (Codex r2 #1–#2): la última revisión, justo antes de encolar el efectivo. `null` = se cobra.
     * - Mesa abierta sin red aquí: su apertura ya confirmada (se promueve y se relee) o su saldo de la cola, que debe seguir
     *   siendo [restanteMostrado] (un rechazo, otro cambio o un cobro propio lo cambian: se pinta el nuevo y no se cobra).
     * - Mesa del SERVIDOR: nada propio sin subir de esa cuenta.
     */
    private suspend fun motivoParaNoCobrar(venueId: String, session: TableSession.Active, restanteMostrado: BigDecimal): String? = try {
        if (!saldoDeMesaSinRed.esperarEscrituras(venueId, session.orderId, listOfNotNull(session.localOrderId), origenesDeLaCuenta())) {
            // hz:80ad6cb1:D2 (Codex c-r3 #1, c-plan-b #6): un cobro de esta cuenta se sigue guardando en esta terminal: todavía no se ve en
            // la cola ni en el SERVIDOR. Lo de otra mesa no espera.
            programarRelectura()
            CUENTA_SE_ACTUALIZA
        } else if (_state.value.remaining.compareTo(restanteMostrado) != 0) {
            // D86 (Codex r5): mientras este cobro esperaba su turno en la fila, una lectura cambió lo que falta.
            "La cuenta cambió: ahora falta ${pesos(_state.value.remaining)}. Revisa antes de cobrar."
        } else if (session.isProvisional || _state.value.isProvisional) {
            if (promoverSiYaSeConfirmo(venueId, session)) {
                CUENTA_SE_ACTUALIZA
            } else if (!session.isProvisional && !repository.esperaSuSeparacion(venueId, session.orderId)) {
                loadCheck() // hz:14c40593:D5: lo que se separó ya subió: lo que debe la original ya lo dice el SERVIDOR.
                CUENTA_SE_ACTUALIZA
            } else {
                when (val saldo = saldoDeLaCola(venueId, session)) {
                    is SaldoSinRed.EnGris -> {
                        _state.update { it.copy(saldoSinRed = saldo, remaining = BigDecimal.ZERO) }
                        saldo.motivo
                    }
                    is SaldoSinRed.Conocido -> if (saldo.porPagar.compareTo(restanteMostrado) != 0) {
                        _state.update { it.copy(saldoSinRed = saldo, remaining = saldo.porPagar) }
                        tableSession.updateTotal(saldo.porPagar)
                        "La cuenta cambió: ahora falta ${pesos(saldo.porPagar)}. Revisa antes de cobrar."
                    } else {
                        _state.update { it.copy(saldoSinRed = saldo) }
                        null
                    }
                }
            }
        } else {
            pendienteDeSubirSeguro(venueId, session)?.also { motivo ->
                _state.update { it.copy(pendienteSinSubir = motivo) }
                programarRelectura()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableCheckout] No se pudo revisar la cuenta antes de cobrar")
        SALDO_NO_RECUPERADO
    }

    /**
     * D49 (18-nov): el último filtro antes de encolar un efectivo de una cuenta del SERVIDOR. `null` = se cobra.
     * - Nunca más de lo que falta (Codex r1 #3): el botón pudo dibujarse con el saldo anterior. Con o sin red.
     * - Con red, la cuenta se vuelve a leer: otro aparato pudo agregar una ronda, cobrar una parte, cobrarla toda o anularla después
     *   de la última lectura. Cobrar con el saldo viejo dejaba el recibo en «Cuenta saldada» con la cuenta todavía debiendo. Si
     *   cambió, se pinta lo nuevo y no se cobra. Se compara en centavos, como sube a la cola (Codex r1 #5).
     * - Si la lectura falla o no llega en [RELECTURA_ANTES_DE_COBRAR_MS], se cobra con lo último que se vio: el efectivo nunca espera
     *   a la red. Si el cajero salió de la cuenta mientras se leía, no se cobra ni se toca la sesión nueva (Codex r1 #2).
     * Sólo se llama dentro de la [fila] y sin nada propio sin subir de esta cuenta (lo que el SERVIDOR todavía no cuenta).
     */
    private suspend fun cuentaCambioAntesDeCobrar(
        venueId: String,
        session: TableSession.Active,
        amount: BigDecimal,
        restanteMostrado: BigDecimal,
        epocaAlTocar: Long,
        cuentaDeLaPantalla: OrderDetail? = null,
        /** hz:80ad6cb1:D2 (dirección B): la tarjeta no sale sin la lectura ([TARJETA_SIN_CONFIRMAR]); el efectivo sí. */
        tarjeta: Boolean = false,
    ): String? {
        lecturaAlCobrar = null
        if (session.isProvisional && !_state.value.separada) return if (tarjeta) TARJETA_SIN_CONFIRMAR else null
        if (amount.enCentavos() > restanteMostrado.enCentavos()) return cuentaCambio(restanteMostrado)
        if (_state.value.isProvisional) return if (tarjeta) TARJETA_SIN_CONFIRMAR else null
        val s = _state.value
        // hz:f0b1dac7:D1 (Codex r2 #1/#2): el cierre en $0.00 no es dinero en el cajón: sin la cuenta releída del SERVIDOR, y la MISMA
        // que vio la cajera, no sale (nunca se queda en la cola por una relectura que no llegó).
        val cierre = amount.signum() == 0
        if (!s.isOnline || !s.letreroConInternet) return if (cierre) CUENTA_EN_CERO_SIN_RED else if (tarjeta) TARJETA_SIN_CONFIRMAR else null
        if (cierre && !s.servidorContesta) return CUENTA_EN_CERO_SIN_RED
        // hz:f0b1dac7:D1 (Codex r3 #5): el cierre sí espera la relectura (con red lenta, 3 s no alcanzaba nunca).
        // hz:80ad6cb1:D2 (dirección B): la tarjeta también espera la relectura, con el mismo tope: con red lenta no se apaga.
        val plazo = if (cierre || tarjeta) RELECTURA_ANTES_DE_CERRAR_MS else RELECTURA_ANTES_DE_COBRAR_MS
        val sello = saldoDeMesaSinRed.sello()
        // hz:80ad6cb1:D2 (dirección A): la foto del dinero propio va ANTES de pedir la cuenta: lo que cambie mientras viaja se compara
        // después con las llaves que trae ([laLecturaNoTraeDineroPropio]). Sin foto no hay con qué comparar: la tarjeta no sale.
        if (tarjeta) fotoAlCobrar = fotoDelDinero(venueId, session, origenesDeLaCuenta(cuentaDeLaPantalla ?: s.check)) ?: return TARJETA_SIN_CONFIRMAR
        val leida = withTimeoutOrNull(plazo) { repository.getOrder(venueId, session.orderId) }
        // hz:14c40593:D5: esta lectura pudo decir con qué llave nació la cuenta (se separó aquí sin red), y a esa llave haber un cobro sin
        // subir: el efectivo le pregunta otra vez a la cola. La tarjeta lo hace después, con su foto ([motivoParaNoSacarLaTarjeta]).
        val porSubir = if (tarjeta) null else leida?.getOrNull()?.let { pendienteDeSubirSeguro(venueId, session, it) }
        if (tableSession.epoch != epocaAlTocar || tableSession.current()?.orderId != session.orderId) return SALISTE_DE_LA_CUENTA
        val detalle = leida?.getOrNull() ?: return if (cierre) CIERRE_SIN_CONFIRMAR else if (tarjeta) TARJETA_SIN_CONFIRMAR else null
        lecturaAlCobrar = detalle
        selloAlCobrar = sello
        // Codex c-r4 #6: el SERVIDOR no pudo decir de qué cuentas nació ésta: su efectivo sin subir podría caer aquí.
        if (tarjeta && detalle.tarjeta?.origenesIncompletos == true) return TARJETA_SIN_CONFIRMAR
        val anulada = detalle.anulada()
        val cobrada = !anulada && detalle.cobrada()
        // hz:d9cc7052:D2 (Codex r1 #5): se la reasignaron a otro mesero con esta pantalla abierta.
        val deOtro = s.copy(check = detalle).mesaDeOtro
        if (deOtro != null && !anulada && !cobrada) {
            pintarLaLecturaDelCobro(detalle, saldoDeLaCuenta(detalle), sello)
            return deOtro
        }
        // Sin `amountLeft` el total no dice cuánto queda tras un abono (Codex r1): el efectivo se cobra como siempre; la tarjeta no sale
        // con un saldo que no se pudo confirmar (Codex c-plan-b, compatibilidad).
        if (!cierre && !anulada && !cobrada && detalle.amountLeft == null) return if (tarjeta) TARJETA_SIN_CONFIRMAR else porSubir
        val saldo = saldoDeLaCuenta(detalle)
        val mismaCuentaParaCerrar = !cierre || (detalle.regaladaCompleta() && detalle.renglones() == (cuentaDeLaPantalla ?: s.check)?.renglones())
        if (!anulada && !cobrada && saldo.enCentavos() == restanteMostrado.enCentavos() && amount.enCentavos() <= saldo.enCentavos() &&
            // Codex c-r4 #3: el cierre en $0.00 no cobra artículos: en «Por artículo» sin nada elegido, se rechazaba siempre.
            mismaCuentaParaCerrar && (cierre || laSeleccionSigue(s, detalle, saldo, amount))
        ) {
            // Codex c-r5 #5 y c-r6 #4: el mismo saldo con otra cuenta (otros renglones, otro descuento; la traía la lectura de fondo que
            // «Tarjeta» canceló): se pinta y sigue.
            if (tarjeta && detalle != s.check) pintarLaLecturaDelCobro(detalle, saldo, sello)
            return porSubir
        }
        pintarLaLecturaDelCobro(detalle, saldo, sello)
        return when {
            anulada -> detalle.avisoDeAnulada()
            cobrada -> CUENTA_COBRADA_EN_OTRO_APARATO
            cierre -> CUENTA_CAMBIO_ANTES_DE_CERRAR
            // Codex r4 #2: el SERVIDOR aparta lo que otro cobro todavía en curso está cobrando (un QR de cripto, D4): «falta $0.00»
            // confundía, y si ese cobro se cancela la pantalla no se entera sola. hz:97eaf58b:D2: si regalaron todo lo que faltaba, no hay tal cobro.
            saldo.signum() == 0 && !detalle.regaladaCompleta() -> OTRO_COBRO_EN_CURSO
            else -> cuentaCambio(saldo)
        }
    }

    /** hz:14c40593:D5: la versión de la lectura de la que parte lo que se cobra: la del toque, la que se ve o la de antes de separarla sin red. */
    private fun versionVista(): Int? =
        lecturaAlCobrar?.version ?: _state.value.check?.version ?: (_state.value.saldoSinRed as? SaldoSinRed.Conocido)?.version

    /** La lectura del toque ([cuentaCambioAntesDeCobrar]) pasa a ser la cuenta que se ve. */
    private fun pintarLaLecturaDelCobro(detalle: OrderDetail, saldo: BigDecimal, sello: Long) {
        // Es la lectura más nueva: una que viajaba antes ya no manda (D86).
        lecturasIniciadas++
        tableSession.updateVersion(detalle.version)
        revisarLasPartes(detalle.cobradoSinPropina(), detalle)
        tableSession.updateTotal(saldo)
        // hz:80ad6cb1:D2: sólo se llega sin nada propio sin subir: la lectura ya lo cuenta todo.
        selloDeLaCuenta = sello
        marcaDeLaCuenta = marcaDeSaldo
        val vivos = detalle.renglonesPorCobrar()
        _state.update {
            it.copy(
                check = detalle,
                remaining = saldo,
                efectivoPorConfirmar = BigDecimal.ZERO,
                // Codex c-plan-b #4: lo elegido que ya no está en la cuenta (otro aparato lo quitó o lo cobró) deja de estar elegido.
                selectedItemIds = it.selectedItemIds intersect vivos,
            )
        }
    }

    private fun cuentaCambio(saldo: BigDecimal) = "La cuenta cambió: ahora falta ${pesos(saldo)}. Revisa antes de cobrar."

    /**
     * hz:80ad6cb1:D2 (Codex c-plan-b #4): en «Por artículo», lo elegido sigue en la cuenta recién leída, sin pagar, y suma lo mismo. Con el
     * mismo saldo, un artículo quitado y otro igual agregado pasaba: el SERVIDOR reparte el cobro con los ids que manda la terminal.
     */
    private fun laSeleccionSigue(s: TableCheckoutState, detalle: OrderDetail, saldo: BigDecimal, amount: BigDecimal): Boolean {
        if (s.splitType != CheckoutSplitType.PERPRODUCT) return true
        val vivos = detalle.renglonesPorCobrar()
        // Esta lectura ya cuenta el efectivo propio: por confirmar ya no queda nada.
        val conLaLectura = s.copy(check = detalle, remaining = saldo, efectivoPorConfirmar = BigDecimal.ZERO)
        return s.selectedItemIds.isNotEmpty() && s.selectedItemIds.all(vivos::contains) &&
            chargeableAmount(conLaLectura).enCentavos() == amount.enCentavos()
    }

    /**
     * D49 (Codex r2 #2): `true` (y el aviso) si el saldo con que se dibujó el botón ya no es el de la cuenta. `null` = sin dato.
     * hz:d0449812:D1 (Codex r1 #7, r2 #4): o si [amount] es de antes del último cambio en «Cómo dividir el cobro» (la forma, las personas, el
     * monto): se cobraba lo del botón y se guardaba la división nueva.
     */
    private fun botonViejo(restanteDeLaPantalla: BigDecimal?, amount: BigDecimal? = null): Boolean {
        val vigente = _state.value.remaining
        if (restanteDeLaPantalla == null) return false
        val aviso = when {
            // hz:14c40593:D5: recién subida, lo que falta se está leyendo: todavía no es cero.
            restanteDeLaPantalla.enCentavos() != vigente.enCentavos() ->
                if (_state.value.run { check == null && !isProvisional }) CUENTA_SE_ACTUALIZA else cuentaCambio(vigente)
            amount != null && amount.enCentavos() != chargeableAmount().enCentavos() -> DIVISION_CAMBIO
            else -> return false
        }
        // Codex r3 #2: no reemplaza un aviso que el cajero todavía no ha visto («Esta cuenta se anuló» no pasa a «falta $0.00»).
        _state.update { it.copy(avisoDelCobro = it.avisoDelCobro ?: it.yaNoSeCobra ?: aviso) }
        return true
    }

    /**
     * hz:80ad6cb1:D2 (Codex c-plan-b #1): las cuentas de las que nació ésta (cuenta aparte), según la última lectura del SERVIDOR: su
     * efectivo propio sin subir también cae aquí.
     */
    private fun origenesDeLaCuenta(detalle: OrderDetail? = _state.value.check): List<String> =
        saldoDeMesaSinRed.origenesDelServidor(detalle?.tarjeta)

    /**
     * hz:80ad6cb1:D2 (dirección A): el dinero propio de la cuenta en las dos colas y en la libreta ([SaldoDeMesaSinRed.fotoDelDinero] +
     * [DineroDeTarjetaDeLaCuenta.fotoDeLaLibreta]); [desde] = el sello de la lectura, para la foto de después. `null` = no se pudo leer.
     */
    private suspend fun fotoDelDinero(
        venueId: String,
        session: TableSession.Active,
        origenes: List<String>,
        desde: Long? = null,
    ): Map<String, DineroPropio>? = try {
        saldoDeMesaSinRed.fotoDelDinero(venueId, session.orderId, listOfNotNull(session.localOrderId), origenes, desde) +
            dineroDeTarjeta.fotoDeLaLibreta(session.orderId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableCheckout] No se pudo revisar el dinero propio de esta cuenta")
        null
    }

    /** `null` = la cola no se pudo leer: no se sabe qué efectivo propio falta en [detalle]. */
    private suspend fun efectivoPorConfirmarSeguro(venueId: String, session: TableSession.Active, desde: Long, detalle: OrderDetail): BigDecimal? = try {
        saldoDeMesaSinRed.efectivoPorConfirmar(venueId, session.orderId, listOfNotNull(session.localOrderId), desde, detalle)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableCheckout] No se pudo revisar el efectivo por confirmar")
        null
    }

    /** [SaldoDeMesaSinRed.pendienteDeSubir] sin lanzar: si la cola no se puede leer, cuenta como «no se sabe» (en gris). */
    private suspend fun pendienteDeSubirSeguro(
        venueId: String,
        session: TableSession.Active,
        detalle: OrderDetail? = _state.value.check,
    ): String? = try {
        saldoDeMesaSinRed.pendienteDeSubir(
            venueId, session.orderId, listOfNotNull(session.localOrderId), origenesDeLaCuenta(detalle), session.tableId, detalle?.clientCreatedAt,
        )
            // D9 (Codex r1 de la unión): una tarjeta de esta cuenta aprobada que el SERVIDOR todavía no tiene (la PAX enseña
            // «Aprobado» antes de registrarla) tampoco está en la cuenta leída: ni efectivo ni otra tarjeta hasta que suba.
            ?: dineroDeTarjeta.motivo(venueId, session.orderId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableCheckout] No se pudo revisar la cola de esta cuenta")
        SALDO_NO_RECUPERADO
    }

    /**
     * D86 (Codex r0 #2): `true` si la apertura sin red de [session] ya está confirmada en la cola y se promovió la sesión. hz:14c40593:D5: o si
     * era una cuenta separada y no se pudo: la sesión ya es la de la original y la pantalla lo dice.
     */
    private suspend fun promoverSiYaSeConfirmo(venueId: String, session: TableSession.Active): Boolean {
        if (!session.isProvisional) return false
        val apertura = saldoDeMesaSinRed.aperturaConfirmada(venueId, session.orderId) ?: run {
            val noSeSeparo = separarCuenta.regresarSiNoSeSeparo(venueId, session) ?: return false
            _state.update { it.copy(avisoDelCobro = noSeSeparo) }
            return true
        }
        tableSyncCoordinator.onAck(SyncIntentTypes.OPEN_TABLE, session.orderId, apertura.orderId, apertura.orderNumber, apertura.version)
        return true
    }

    /** D8: lo pone la pantalla al leer la lista de permisos ([rememberMotivoSinPermisoDeCobrar]). */
    fun ponerPermisoDeCobrar(motivo: String?) {
        _state.update { it.copy(sinPermisoDeCobrar = motivo) }
    }

    /** D86: volvió la red (o el SERVIDOR) sin cuenta leída, o con algo propio sin subir de una mesa del SERVIDOR: se lee sola. */
    private fun releerAlVolver() {
        val s = _state.value
        if (s.check == null || s.pendienteSinSubir != null) reintentar()
    }

    /** hz:d9cc7052:D2 (3b): la hoja del cambio se cerró sola: si fue porque cambió lo que falta, la pantalla lo dice. */
    fun avisarSiCambioLaCuenta(restanteDeLaPantalla: BigDecimal) {
        botonViejo(restanteDeLaPantalla)
    }

    /** D86: «Reintentar» de la pantalla: vuelve a leer y rearma las relecturas automáticas. */
    fun reintentar() {
        relecturasSeguidas = 0
        leerALaVista()
    }

    fun onConnectivityChanged(online: Boolean) {
        _state.update { it.copy(isOnline = online) }
    }

    fun selectSplitType(type: CheckoutSplitType) {
        _state.update { it.copy(splitType = type, errorMessage = null) }
    }

    /**
     * hz:80ad6cb1:D2 (r4 #3, Codex b-r3 #7): el campo enseña lo que se tecleó o pegó, tal cual; si no son pesos con centavos, lo marca
     * y no se cobra nada ([chargeableAmount]). Nunca se queda en silencio con el monto de antes.
     */
    fun setCustomAmountInput(text: String) {
        _state.update { it.copy(customAmountInput = text) }
    }

    /** hz:d0449812:D1 (Codex r3 #2, r4 #2): con un cobro saliendo no se cambia cuántas personas faltan ni por cuántas se cobra. */
    fun setEqualParts(parts: Int) {
        val p = parts.coerceIn(PARTES)
        // Codex r6: «−» con 2 personas no cambia nada; no es una corrección.
        if (cobroEnCurso() || p == _state.value.equalParts) return
        // Codex r5 #1: el número que escribe el mesero manda: un cobro que todavía no se ve en la cuenta ya no se lo mueve al entrar.
        tableSession.current()?.partes?.let { tableSession.updatePartes(it.copy(faltan = p, enCamino = it.enCamino?.copy(personas = 0))) }
        _state.update { it.copy(equalParts = p, equalPartsPayingFor = it.equalPartsPayingFor.coerceIn(1, p)) }
    }

    fun setEqualPartsPayingFor(parts: Int) {
        if (cobroEnCurso()) return
        _state.update { it.copy(equalPartsPayingFor = parts.coerceIn(1, it.equalParts)) }
    }

    /** hz:d0449812:D1: las personas que faltan por pagar. Con una sola ya no hay nada que dividir: «Cuenta completa» (también en la Nexgo). */
    private fun TableCheckoutState.conPartesQueFaltan(faltan: Int): TableCheckoutState = if (faltan >= 2) {
        copy(splitType = CheckoutSplitType.EQUALPARTS, equalParts = faltan, equalPartsPayingFor = 1, faltanPartes = true)
    } else {
        copy(splitType = CheckoutSplitType.FULLPAYMENT, equalParts = 2, equalPartsPayingFor = 1, faltanPartes = false)
    }

    /**
     * hz:d0449812:D1: sale un cobro de esta cuenta, que lleva [cobrado] sin él. Se anota ANTES de mandarlo, en la mesa y no en la pantalla:
     * si el mesero sale mientras se guarda, o la tarjeta abre otra pantalla, la siguiente sabe qué esperar ([revisarLasPartes]).
     */
    private fun saleUnCobro(solicitud: CardChargeRequest, cobrado: BigDecimal, pagosAntes: Set<String>? = null) {
        val faltan = solicitud.equalPartsPartySize ?: tableSession.current()?.partes?.faltan ?: return
        val enCamino = TableSession.CobroEnCamino(solicitud.amount, solicitud.equalPartsPayedFor, pagosAntes)
        tableSession.updatePartes(TableSession.PartesPorCobrar(faltan, cobrado, enCamino))
    }

    /** Codex r5 #2: la tarjeta entregada ni se intentó: ya no se espera, y un abono igual de otra terminal no se confunde con ella. */
    private fun noSalioElCobro() {
        if (entrega?.epoca != tableSession.epoch) return
        tableSession.current()?.partes?.let { tableSession.updatePartes(it.copy(enCamino = null)) }
    }

    /** El cobro que salió ya entró: faltan menos personas. */
    private fun entroElCobro() {
        val partes = tableSession.current()?.partes ?: return
        val cobro = partes.enCamino ?: return
        val faltan = partes.faltan - (cobro.personas ?: return olvidarLasPartes())
        tableSession.updatePartes(TableSession.PartesPorCobrar(faltan, partes.cobrado + cobro.importe).takeIf { faltan >= 2 })
        _state.update { it.conPartesQueFaltan(faltan) }
    }

    /** Ya no se sabe cuántas personas faltan: se empieza de cero, como al abrir la cuenta. Lo que el mesero eligió en otra forma se respeta. */
    private fun olvidarLasPartes() {
        tableSession.updatePartes(null)
        _state.update { if (it.splitType == CheckoutSplitType.EQUALPARTS) it.conPartesQueFaltan(0) else it.copy(faltanPartes = false) }
    }

    /**
     * Lo recordado contra lo [cobrado] de la cuenta según el SERVIDOR (más el efectivo propio que esa lectura todavía no cuenta) o, en una
     * mesa abierta sin red, según la cola. Igual que antes: el cobro que salió no ha entrado (rechazado, cancelado o sin subir). Más ese cobro: entró. Cualquier otra cosa: cobró
     * otro aparato o hubo una devolución (Codex r1 #1 y #2). Se mira lo cobrado y no lo que falta: un platillo agregado lo mueve y no
     * cambia cuántas personas pagan.
     */
    private fun revisarLasPartes(cobrado: BigDecimal, detalle: OrderDetail? = null) {
        val partes = tableSession.current()?.partes ?: return
        val enCamino = partes.enCamino
        // Codex r2 #2, r3 #1 y r4 #1: la tarjeta de aquí es UN pago nuevo de ese importe en «Partes iguales». Si se canceló, ni lo que otro
        // aparato abone en otra forma ni una parte anterior igual la prueban.
        val esDeOtro = enCamino?.pagosAntes != null && detalle?.payments?.none {
            it.id !in enCamino.pagosAntes && it.status == "COMPLETED" && it.splitType == CheckoutSplitType.EQUALPARTS.wireValue &&
                it.amount.enCentavos() == enCamino.importe.enCentavos()
        } == true
        when {
            cobrado.enCentavos() == partes.cobrado.enCentavos() -> Unit
            enCamino != null && !esDeOtro && cobrado.enCentavos() == (partes.cobrado + enCamino.importe).enCentavos() -> entroElCobro()
            else -> olvidarLasPartes()
        }
    }

    fun toggleItemSelected(itemId: String) {
        _state.update {
            val selected = it.selectedItemIds
            if (it.check?.renglonesPorCobrar()?.contains(itemId) != true) return@update it
            it.copy(selectedItemIds = if (itemId in selected) selected - itemId else selected + itemId)
        }
    }

    /** Igual que [setCustomAmountInput]: se ve lo que se tecleó; si no son pesos con centavos, se marca y no se cobra nada. */
    fun setTip(text: String) {
        _state.update { it.copy(tipInput = text) }
    }

    /**
     * Monto a cobrar según el modo de división elegido — SIEMPRE acotado a
     * [TableCheckoutState.remaining] (nunca se puede cobrar más de lo que se
     * debe, sin importar lo que el mesero haya tecleado).
     */
    fun chargeableAmount(s: TableCheckoutState = _state.value): BigDecimal {
        val remaining = s.remaining
        // hz:9a3fa1e1:D4: con la propina mal escrita no sale ningún cobro: saldría sin ella y sin avisar.
        if (remaining <= BigDecimal.ZERO || s.propinaMalEscrita) return BigDecimal.ZERO
        return when (s.splitType) {
            CheckoutSplitType.FULLPAYMENT -> remaining

            CheckoutSplitType.CUSTOMAMOUNT -> {
                // hz:80ad6cb1:D2: la misma regla que al teclear: sin ella no se cobra nada.
                val entered = s.customAmountInput.trim().takeIf(::montoConCentavos)?.toBigDecimalOrNull() ?: return BigDecimal.ZERO
                if (entered <= BigDecimal.ZERO) BigDecimal.ZERO else entered.min(remaining)
            }

            CheckoutSplitType.EQUALPARTS -> {
                // hz:d0449812:D1 (Codex r1 #6): los centavos que no dan exacto los pagan las primeras personas, uno cada una. Cobrar
                // varias juntas suma lo mismo que una por una ($100 entre 6, cinco juntas: $83.34, no $83.35).
                val centavos = remaining.enCentavos()
                val pagan = s.equalPartsPayingFor.toLong()
                BigDecimal.valueOf(centavos / s.equalParts * pagan + minOf(pagan, centavos % s.equalParts), 2)
            }

            CheckoutSplitType.PERPRODUCT -> s.importePorProducto(s.selectedItemIds).min(remaining)
        }
    }

    /** Payload para TARJETA — ver KDoc de la clase y de [CardChargeRequest]. */
    fun buildPaymentPayload(amount: BigDecimal): CardChargeRequest {
        val session = checkNotNull(tableSession.current()) { "buildPaymentPayload() sin sesión de mesa activa" }
        val s = _state.value
        return CardChargeRequest(
            orderId = session.orderId,
            orderNumber = session.orderNumber,
            amount = amount,
            splitType = s.splitType,
            equalPartsPartySize = if (s.splitType == CheckoutSplitType.EQUALPARTS) s.equalParts else null,
            equalPartsPayedFor = if (s.splitType == CheckoutSplitType.EQUALPARTS) s.equalPartsPayingFor else null,
            paidProductIds = if (s.splitType == CheckoutSplitType.PERPRODUCT) s.selectedItemIds.toList() else emptyList(),
            tipAmount = s.tipAmount,
        )
    }

    /**
     * D9: el botón «Tarjeta». Reserva el cobro y arma la solicitud CON la propina escrita. `null` si no sale: ya hay un cobro en curso
     * (efectivo esperando respuesta, o una tarjeta que se está abriendo: la misma propina no sale en dos pagos, Codex r1 #2), o lo que
     * falta no se pudo confirmar. La navegación avisa después cómo terminó: [cobroConTarjetaEntregado] o [cobroConTarjetaNoSalio].
     *
     * hz:80ad6cb1:D2 (dirección B, founder 13-dic): al tocarla hace, EN LA [fila], lo mismo que el efectivo al tocarlo: espera lo que se
     * está guardando y revisa lo propio sin subir ([motivoParaNoCobrar]), y relee la cuenta del SERVIDOR ([cuentaCambioAntesDeCobrar]):
     * sólo sale si lo que falta es lo que vio la cajera. A diferencia del efectivo, sin esa lectura no sale ([TARJETA_SIN_CONFIRMAR]): la
     * tarjeta ya necesita la red. Mientras, el botón enseña su carga ([TableCheckoutState.isHandingOffToCard]). Quien llama lo hace desde
     * el alcance de su pantalla: si la pantalla se va, la revisión se cancela y no navega.
     */
    suspend fun prepararCobroConTarjeta(
        amount: BigDecimal,
        restanteDeLaPantalla: BigDecimal? = null,
        /**
         * hz:80ad6cb1:D2 (dirección A tras Codex c-r7, founder 14-dic): el sistema de pagos de la PAX ya está listo. Si no, no se espera
         * dentro del toque (cada espera dejaba cambiar algo a medio cobro): se avisa y la cajera vuelve a tocar, como Square sin lector.
         */
        terminalLista: Boolean = true,
    ): CardChargeRequest? {
        if (!puedeSalirLaTarjeta(restanteDeLaPantalla, amount, _state.value.isHandingOffToCard)) return null
        if (!terminalLista) {
            _state.update { it.copy(errorMessage = null, avisoDelCobro = SISTEMA_DE_PAGOS_PREPARANDOSE) }
            return null
        }
        _state.update { it.copy(isHandingOffToCard = true, errorMessage = null, avisoDelCobro = null) }
        var solicitud: CardChargeRequest? = null
        var cancelo = false
        try {
            val s = _state.value
            val session = tableSession.current() ?: return null
            val vId = venueId ?: return null
            val restanteMostrado = s.remaining
            val epocaAlTocar = tableSession.epoch
            // Codex c-plan-b #5: importe, división, artículos y propina salen de la MISMA foto: la del toque.
            val alTocar = buildPaymentPayload(amount)
            val importeAlTocar = chargeableAmount(s)
            // Codex c-r4 #7: si la tarjeta no sale, la lectura que se canceló se vuelve a pedir (su cambio de la cola sigue ahí).
            cancelo = soltarLecturas()
            // Codex c-plan-b #6: el tope cuenta desde el toque, también la espera de turno detrás de otra lectura de la cuenta.
            val termino = withTimeoutOrNull(RELECTURA_ANTES_DE_CERRAR_MS) {
                fila.withLock { solicitud = revisarLaTarjeta(vId, session, restanteMostrado, epocaAlTocar, alTocar, importeAlTocar) }
            }
            if (termino == null) _state.update { it.copy(avisoDelCobro = TARJETA_SIN_CONFIRMAR) }
            val leida = lecturaAlCobrar
            entrega = solicitud?.let {
                Entrega(
                    it, importeAlTocar, restanteMostrado, epocaAlTocar,
                    cobrado = leida?.cobradoSinPropina() ?: BigDecimal.ZERO,
                    pagosAntes = leida?.payments.orEmpty().map { p -> p.id }.toSet(),
                )
            }
        } finally {
            if (solicitud == null) _state.update { it.copy(isHandingOffToCard = false) }
            if (solicitud == null && cancelo) cargar(reproducir = false)
        }
        return solicitud
    }

    /** Lo que deja salir «Tarjeta» al tocarla. [enCurso] = ya hay una tarjeta abriéndose. */
    private fun puedeSalirLaTarjeta(restanteDeLaPantalla: BigDecimal?, amount: BigDecimal, enCurso: Boolean): Boolean {
        // D49 (Codex r2 #2): lo mismo que el efectivo: no sale una tarjeta con el importe de un saldo anterior.
        if (botonViejo(restanteDeLaPantalla, amount)) return false
        val s = _state.value
        // D90: se revalida al tocar, no sólo al pintar el botón (un toque que llegó en el cuadro anterior a la gris).
        // D9 (encargo 49276c): tras entregar una tarjeta, no sale otra con el saldo de antes de releer.
        if (s.isProcessingCash || enCurso || s.saldoPorConfirmar || !s.cardPaymentEnabled) return false
        // D92: con un descuento o cargo en camino, o la cuenta por confirmar, no sale con el importe de antes (ya va en lo de arriba).
        return s.pendienteSinSubir == null && s.cambiosEnCamino == 0
    }

    /** Lo que revisa «Tarjeta» dentro de la [fila] (ver [prepararCobroConTarjeta]). `null` = no sale, con su aviso ya puesto. */
    private suspend fun revisarLaTarjeta(
        venueId: String,
        session: TableSession.Active,
        restanteMostrado: BigDecimal,
        epocaAlTocar: Long,
        alTocar: CardChargeRequest,
        importeAlTocar: BigDecimal,
    ): CardChargeRequest? {
        // Codex c-plan-b #5: la cajera cambió la división, los artículos o la propina mientras se revisaba.
        val noSale = motivoParaNoSacarLaTarjeta(venueId, session, alTocar.amount, restanteMostrado, epocaAlTocar)
            ?: NoSale(SELECCION_CAMBIO).takeIf {
                chargeableAmount().enCentavos() != importeAlTocar.enCentavos() || buildPaymentPayload(alTocar.amount) != alTocar
            }
            ?: return alTocar
        _state.update {
            if (noSale.enLaPantalla) {
                it.copy(errorMessage = noSale.texto, pendienteSinSubir = if (noSale.porSubir) noSale.texto else it.pendienteSinSubir)
            } else {
                it.copy(avisoDelCobro = noSale.texto)
            }
        }
        return null
    }

    /** Por qué una tarjeta no sale. [enLaPantalla] = va en el mensaje de la pantalla, no en el aviso; [porSubir] = además deja los botones en gris. */
    private class NoSale(val texto: String, val enLaPantalla: Boolean = false, val porSubir: Boolean = false)

    /**
     * La revisión de la cuenta antes de una tarjeta, la MISMA al tocar «Tarjeta» y justo antes de preparar el lector
     * ([revisarAntesDelLector]). Sólo dentro de la [fila]. `null` = la cuenta sigue igual.
     */
    private suspend fun motivoParaNoSacarLaTarjeta(
        venueId: String,
        session: TableSession.Active,
        amount: BigDecimal,
        restanteMostrado: BigDecimal,
        epocaAlTocar: Long,
    ): NoSale? {
        motivoParaNoCobrar(venueId, session, restanteMostrado)?.let { return NoSale(it, enLaPantalla = true) }
        fotoAlCobrar = null
        cuentaCambioAntesDeCobrar(venueId, session, amount, restanteMostrado, epocaAlTocar, tarjeta = true)?.let { return NoSale(it) }
        // hz:80ad6cb1:D2 (dirección A, founder 14-dic; Codex c-plan-b #2, c-r4 #2, c-r5 #1 y #6): UNA regla. Todo el dinero propio de la
        // cuenta (efectivo de Mesas y de la pantalla de tarjeta, tarjetas de la cola y de la libreta) que entró, cambió o salió mientras
        // viajaba la lectura, o que sigue subiendo, tiene que venir en ella con su llave. Si no, no sale. Un fallo al leer lo propio sólo
        // apaga «Tarjeta» (c-r5 #6): el efectivo no depende de esto.
        val leida = lecturaAlCobrar
        val antes = fotoAlCobrar
        val despues = if (leida == null || antes == null) null else fotoDelDinero(venueId, session, origenesDeLaCuenta(leida), selloAlCobrar)
        // hz:d9cc7052:D2 (Codex plan-r2 #1): leer lo propio también suspende: la mesa pudo cambiar después de leer la cuenta.
        if (tableSession.epoch != epocaAlTocar || tableSession.current()?.orderId != session.orderId) return NoSale(SALISTE_DE_LA_CUENTA)
        if (leida == null || antes == null || despues == null) return NoSale(TARJETA_SIN_CONFIRMAR)
        if (laLecturaNoTraeDineroPropio(antes, despues, saldoDeMesaSinRed.salidasDesde(selloAlCobrar), leida.payments)) {
            // El mensaje de la cola si todavía lo hay; si ya subió (la lectura llegó antes que él), el de un cobro por sincronizar.
            val motivo = pendienteDeSubirSeguro(venueId, session, leida).takeIf { it != SALDO_NO_RECUPERADO }
                ?: MESA_COBRO_SIN_SINCRONIZAR
            programarRelectura()
            return NoSale(motivo, enLaPantalla = true, porSubir = true)
        }
        return null
    }

    /** Lo que salió con la última tarjeta: con eso se revisa otra vez la cuenta justo antes de preparar el lector. */
    private class Entrega(
        val solicitud: CardChargeRequest,
        val importe: BigDecimal,
        val restante: BigDecimal,
        val epoca: Long,
        /** hz:d0449812:D1: lo que la cuenta llevaba cobrado al salir esta tarjeta, y con qué pagos. */
        val cobrado: BigDecimal,
        val pagosAntes: Set<String>,
    )
    private var entrega: Entrega? = null

    /**
     * hz:59bd10f3:D2: lo que falta de la cuenta después del cobro que se entregó (lo leído menos lo entregado, sin propina). El recibo de
     * la PAX lo enseña cuando el SERVIDOR todavía no contó ese cobro. Lo entregado es el importe que VIAJÓ al cobro (el del botón), no el
     * que la pantalla calculaba en ese instante. `null` = no se entregó nada.
     */
    fun quedaDespuesDeLoEntregado(): BigDecimal? = entrega?.let { (it.restante - it.solicitud.amount).max(BigDecimal.ZERO) }

    /**
     * hz:d9cc7052:D2 (bloque 2): entre «Tarjeta» y el lector el CLIENTE califica y elige propina, y otra caja pudo cobrar, abonar o cancelar.
     * Repite la revisión de [prepararCobroConTarjeta] con lo que se entregó (no con la pantalla: la casilla de propina ya se vació). La pide
     * la puerta del lector (`PuertaDelLector`) en cada intento con tarjeta de esta mesa, también en «Reintentar».
     *
     * Si la cuenta ya no es la misma, «Cobrar mesa» se queda con el aviso; la propina que escribió el mesero vuelve a su casilla sólo si la
     * pantalla de cobro nunca intentó cobrar ([yaSeIntentoCobrar]): tras un intento, pudo haberse cobrado con él. El saldo sigue por
     * confirmar (Codex plan-r1 #6): se relee al volver al frente, como siempre.
     *
     * hz:2c97a6ba:D2: con [efectivo] («Efectivo» de «Método de Pago» y «Cobrar en Efectivo» tras un error) la revisión es la de «Efectivo» de
     * «Cobrar mesa» (D49): se relee en 3 s a lo más y, sin red o sin respuesta, se cobra con lo último que se vio.
     */
    suspend fun revisarAntesDelLector(yaSeIntentoCobrar: Boolean, efectivo: Boolean = false): RevisionDelLector {
        fun regresar(aviso: String): RevisionDelLector {
            if (!yaSeIntentoCobrar) cobroConTarjetaNoSeIntento()
            entrega = null
            _state.update { it.copy(avisoDelCobro = aviso) }
            return RevisionDelLector.Regresa(aviso)
        }
        val entregada = entrega
        val session = tableSession.current()
        val vId = venueId
        if (entregada == null || session == null || vId == null || tableSession.epoch != entregada.epoca) return regresar(SALISTE_DE_LA_CUENTA)
        soltarLecturas()
        var noSale: NoSale? = null
        val termino = withTimeoutOrNull(RELECTURA_ANTES_DE_CERRAR_MS) {
            fila.withLock {
                val importe = entregada.solicitud.amount
                noSale = if (efectivo) {
                    (motivoParaNoCobrar(vId, session, entregada.restante)
                        ?: cuentaCambioAntesDeCobrar(vId, session, importe, entregada.restante, entregada.epoca))?.let { NoSale(it) }
                } else {
                    motivoParaNoSacarLaTarjeta(vId, session, importe, entregada.restante, entregada.epoca)
                }
                noSale = noSale ?: NoSale(cuentaCambio(_state.value.remaining)).takeIf {
                        chargeableAmount().enCentavos() != entregada.importe.enCentavos() ||
                            buildPaymentPayload(entregada.solicitud.amount).copy(tipAmount = entregada.solicitud.tipAmount) != entregada.solicitud
                    }
            }
        }
        if (termino == null) return RevisionDelLector.SinConfirmar(if (efectivo) CUENTA_SE_ACTUALIZA else TARJETA_SIN_CONFIRMAR)
        val motivo = noSale?.texto ?: return RevisionDelLector.Sigue.also {
            dineroDeTarjeta.anotarCuentaVista(session.orderId, versionVista())
        }
        return if (motivo == TARJETA_SIN_CONFIRMAR) RevisionDelLector.SinConfirmar(motivo) else regresar(motivo)
    }

    /**
     * hz:d9cc7052:D2 (visto en la N86 el 14-dic): el mesero salió del cobro sin haberlo intentado (ni tarjeta ni efectivo): la propina que
     * escribió vuelve a su casilla, una sola vez. Antes se perdía. El saldo sigue por confirmar: se relee al volver al frente.
     */
    fun cobroConTarjetaNoSeIntento() {
        val propina = propinaDeLaEntrega ?: return
        propinaDeLaEntrega = null
        noSalioElCobro()
        entrega = null
        _state.update { it.copy(tipInput = it.tipInput.ifBlank { propina }) }
    }

    /**
     * «Cobrar» ya recibió la solicitud: la propina viajó con ella y la casilla se vacía (una propina,
     * un cobro). Si esta pantalla vuelve a cobrar otra parte de la cuenta (la pila de navegación la
     * conserva), no la repite.
     */
    fun cobroConTarjetaEntregado() {
        // D9 (encargo 49276c): desde aquí el saldo de esta pantalla puede ser el de ANTES de la tarjeta.
        marcaDeSaldo++
        alFrenteDesdeLaEntrega = false
        propinaDeLaEntrega = _state.value.tipInput
        entrega?.let { saleUnCobro(it.solicitud, it.cobrado, it.pagosAntes) }
        _state.update {
            it.copy(isHandingOffToCard = false, tipInput = "", saldoPorConfirmar = true, revisandoSaldo = false)
        }
    }

    /**
     * D9 (encargo 49276c): la pantalla volvió a quedar al frente (p. ej. con el «atrás» del sistema desde «Aprobado»,
     * que no pasa por «Continuar pagando»). Si entregó una tarjeta, relee la cuenta antes de dejar cobrar otra vez.
     */
    fun alVolverAlFrente() {
        if (!alFrenteDesdeLaEntrega) {
            // Primera vez al frente tras la entrega: lo que salió mientras «Cobrar» estaba abierto ya no vale.
            marcaDeSaldo++
            alFrenteDesdeLaEntrega = true
        }
        if (_state.value.saldoPorConfirmar) loadCheck()
    }

    /** «Cobrar» no se abrió (la terminal no estaba lista): la casilla CONSERVA la propina (Codex r1 #1). */
    fun cobroConTarjetaNoSalio() {
        _state.update { it.copy(isHandingOffToCard = false) }
    }

    /** La propina que viajó con la última tarjeta entregada, por si «Cobrar» se cierra sin abrir «Método de Pago». */
    private var propinaDeLaEntrega: String? = null

    /**
     * hz:80ad6cb1:D2 (Codex c-r8 #1, c-r9 #3): «Cobrar» se cerró sin mostrar «Método de Pago» (la PAX no estaba lista al llegar; desde
     * Mesas no se la espera): no salió ninguna tarjeta, así que se deshace la entrega. La propina que viajó vuelve a la casilla (si la
     * cajera no escribió otra), el saldo vuelve a ser el de antes (no hay tarjeta que confirmar: «Efectivo» y «Tarjeta» no se quedan en
     * gris sin red) y la pantalla lo dice. Sólo la PRIMERA marca tras una entrega.
     */
    fun cobroConTarjetaNoAbrio() {
        val propina = propinaDeLaEntrega ?: run {
            _state.update { it.copy(isHandingOffToCard = false, avisoDelCobro = SISTEMA_DE_PAGOS_PREPARANDOSE) }
            return
        }
        propinaDeLaEntrega = null
        noSalioElCobro()
        _state.update {
            it.copy(
                isHandingOffToCard = false,
                tipInput = it.tipInput.ifBlank { propina },
                saldoPorConfirmar = false,
                revisandoSaldo = false,
                avisoDelCobro = SISTEMA_DE_PAGOS_PREPARANDOSE,
            )
        }
    }

    /** hz:80ad6cb1:D2 (Codex c-r7 #4): el sistema de pagos se cayó entre la revisión y la entrega: no sale, con su aviso y la propina escrita. */
    fun sistemaDePagosNoListo() {
        _state.update { it.copy(isHandingOffToCard = false, avisoDelCobro = SISTEMA_DE_PAGOS_PREPARANDOSE) }
    }

    /**
     * "Cobro en efectivo" — ver KDoc de [TablesRepository.payCash] para el
     * mecanismo write-ahead + replay inmediato. Funciona offline a propósito
     * (regla dura de la Task 8: "cash *can* go offline; card cannot").
     */
    fun payCash(
        amount: BigDecimal,
        restanteDeLaPantalla: BigDecimal? = null,
        cuentaDeLaPantalla: OrderDetail? = null,
        /** hz:d9cc7052:D2 (3b): con cuánto pagó el cliente; sólo para el recibo en pantalla ([CashReceiptSummary.recibido]). */
        recibido: BigDecimal? = null,
    ) {
        val session = tableSession.current()
        if (session == null) {
            _state.update { it.copy(errorMessage = "No hay mesa activa") }
            return
        }
        val vId = venueId
        if (vId == null) {
            _state.update { it.copy(errorMessage = SIN_SUCURSAL) }
            return
        }
        // hz:f0b1dac7:D1: $0 sólo cierra una cuenta regalada completa ([TableCheckoutState.cierraEnCero]), y sólo con red (Codex r1 #4/#5).
        val cierreEnCero = amount.signum() == 0
        if (amount.signum() < 0 || (cierreEnCero && !_state.value.cierraEnCero)) {
            _state.update { it.copy(errorMessage = "Ingresa un monto válido") }
            return
        }
        // Codex r5 #4: el pie ya dice por qué espera; el toque no lo repite como aviso pasajero.
        if (cierreEnCero && _state.value.cierreEnCeroEsperaPor != null) return
        // D86: sin cuenta leída (o sin saldo sin red seguro) no se cobra con un número que no es el de la cuenta.
        _state.value.efectivoBloqueadoPor?.let { motivo ->
            _state.update { it.copy(errorMessage = motivo) }
            return
        }
        // D9: una sola reserva de cobro — con una tarjeta abriéndose, el efectivo espera.
        if (_state.value.isProcessingCash || _state.value.isHandingOffToCard) return
        // D9 (encargo 49276c): tras entregar una tarjeta, el saldo de aquí puede ser el de antes: no se cobra hasta releerlo.
        if (_state.value.saldoPorConfirmar) return
        // D49 (Codex r2 #2): el botón se dibujó con el saldo de SU pantalla; si una lectura ya lo cambió, no se cobra con el importe
        // viejo, sea mayor o menor (un segundo toque antes de repintar cobraba $25 sobre una cuenta que ya debía $75).
        if (botonViejo(restanteDeLaPantalla, amount)) return
        // hz:d0449812:D1 (Codex r3 #3): en «Por producto» no hay efectivo; este toque es de la forma anterior, que pedía el mismo importe.
        if (!cierreEnCero && _state.value.splitType == CheckoutSplitType.PERPRODUCT) {
            _state.update { it.copy(avisoDelCobro = DIVISION_CAMBIO) }
            return
        }
        if (soltarLecturas()) releerAlTerminarElCobro = true
        // hz:f0b1dac7:D1 (founder «A», 11-dic): el cierre en $0.00 va en vivo al SERVIDOR, nunca por la cola.
        if (cierreEnCero) {
            cerrarEnCeroEnVivo(vId, session, tableSession.epoch, cuentaDeLaPantalla)
            return
        }

        // 🧾 Capturado ANTES de mutar el estado: [onPaymentCompleted] (más abajo)
        // recalcula `remaining`, así que "¿este cobro salda la cuenta?" solo se
        // puede leer AQUÍ contra el restante todavía vigente — es la MISMA
        // condición que decide si la mesa se libera sola, ver KDoc de
        // [CashReceiptSummary.isSettlingPayment].
        val remainingBeforeThisPayment = _state.value.remaining
        val tipAtChargeTime = _state.value.tipAmount
        val willSettle = amount >= remainingBeforeThisPayment
        // Sólo en una mesa abierta sin red no se sabe cuánto espera el SERVIDOR; una separada subió con su importe (hz:14c40593:D5).
        val sinSaldoEsperado = session.isProvisional && !_state.value.separada
        // hz:d0449812:D1: la división que se tocó, no la que quede en pantalla mientras el cobro viaja.
        val solicitudAlTocar = buildPaymentPayload(amount)
        // D49 (Codex r1 #2): la sesión que se cobra; si el cajero sale mientras se relee la cuenta, no se cobra.
        val epocaAlTocar = tableSession.epoch

        _state.update { it.copy(isProcessingCash = true, errorMessage = null, avisoDelCobro = null) }
        cobrosIniciados++
        tableSession.efectivoSinGuardar.incrementAndGet()
        viewModelScope.launch {
            // D86 (Codex r5): leer la cuenta, calcular el saldo y cobrar van EN FILA, nunca a la vez.
            fila.withLock {
            // D86 (Codex r2): el saldo se valida AL COBRAR, no sólo cuando se pintó: la cola pudo cambiar después (una apertura
            // rechazada o confirmada, un cobro propio que no ha subido). Si ya no cuadra, no se cobra y se dice por qué.
            val motivo = motivoParaNoCobrar(vId, session, remainingBeforeThisPayment)
            if (motivo != null) {
                _state.update { it.copy(isProcessingCash = false, errorMessage = motivo) }
                alTerminarElCobro()
                return@launch
            }
            // D49: otro aparato pudo cambiar la cuenta después de la última lectura. El aviso va en `avisoDelCobro` (Codex r1 #4):
            // cambiar la forma de dividir borra `errorMessage`.
            val cambio = cuentaCambioAntesDeCobrar(vId, session, amount, remainingBeforeThisPayment, epocaAlTocar)
            if (cambio != null) {
                _state.update { it.copy(isProcessingCash = false, avisoDelCobro = cambio) }
                // Codex r2 #3: si el cajero salió de la cuenta, lo pospuesto no corre sobre la sesión que quedó activa.
                if (cambio == SALISTE_DE_LA_CUENTA) releerAlTerminarElCobro = false else alTerminarElCobro()
                return@launch
            }
            saleUnCobro(
                solicitudAlTocar,
                cobrado = tableSession.current()?.partes?.cobrado ?: _state.value.run {
                    (saldoSinRed as? SaldoSinRed.Conocido)?.cobrado ?: ((check?.cobradoSinPropina() ?: BigDecimal.ZERO) + efectivoPorConfirmar)
                },
            )
            repository.payCash(
                venueId = vId,
                orderId = session.orderId,
                isProvisional = session.isProvisional,
                amount = amount,
                tip = tipAtChargeTime,
                // D86: lo que esta pantalla creía que debía la cuenta antes del cobro (rastro en el SERVIDOR si no cuadra).
                saldoEsperado = if (sinSaldoEsperado) null else SaldoVisto(remainingBeforeThisPayment, versionVista()),
            ).fold(
                onSuccess = { outcome ->
                    // hz:80ad6cb1:D2: la cuenta que se ve todavía no lo trae: sale como «Efectivo por confirmar» hasta que una lectura lo traiga
                    // (pendiente en la cola, o confirmado después de su sello: la cola lo marca al confirmarlo, [RelojDeLaCola]).
                    _state.update {
                        it.copy(
                            isProcessingCash = false,
                            // hz:80ad6cb1:D2 (Codex b-r4 #4): el renglón sólo existe con la tarjeta del SERVIDOR nuevo.
                            efectivoPorConfirmar = if (it.check?.tarjeta != null) it.efectivoPorConfirmar + amount else it.efectivoPorConfirmar,
                            // hz:80ad6cb1:D2 (Codex b-r4 #1): un cobro que quedó en la cola frena la tarjeta desde ya, no hasta que
                            // termine la relectura (es lo que D86 haría al releer; la relectura lo quita cuando suba).
                            pendienteSinSubir = if (outcome.queued && !it.isProvisional) {
                                it.pendienteSinSubir ?: MESA_COBRO_SIN_SINCRONIZAR
                            } else {
                                it.pendienteSinSubir
                            },
                            // D9: la propina ya se cobró con ESTE pago; la siguiente parte de la cuenta no la repite. Tampoco el monto:
                            // se quedaba en 200 y «Efectivo $200.00» listo para tocarse otra vez (hz:9a3fa1e1:D4).
                            tipInput = "",
                            customAmountInput = "",
                            notice = when {
                                outcome.queued -> "Sin conexión — cobro guardado; se sincronizará solo"
                                else -> "Cobro registrado"
                            },
                            // 🧾 Receipt: on EVERY cash payment (queued or not) — closes
                            // the asymmetry with TARJETA (which already ends on
                            // "Cobrar"'s success screen with a receipt). See KDoc of
                            // [CashReceiptSummary].
                            cashReceipt = CashReceiptSummary(
                                amount = amount,
                                tipAmount = tipAtChargeTime,
                                totalAmount = amount + tipAtChargeTime,
                                orderNumber = outcome.orderNumber ?: session.orderNumber,
                                receiptUrl = outcome.receiptUrl,
                                autofacturaAvailable = outcome.autofacturaAvailable,
                                queued = outcome.queued,
                                isSettlingPayment = willSettle,
                                recibido = recibido,
                                cuenta = cuentaDeLaPantalla ?: it.check,
                            ),
                        )
                    }
                    onPaymentCompleted(amount)
                    entroElCobro()
                    // D86 (Codex r0 #2): reproducir la cola para este cobro pudo confirmar la apertura sin avisar a la sesión. Va
                    // DESPUÉS de descontar el cobro: así la liberación (si saldó) ya tomó su cuenta local y el restante de un
                    // cobro parcial lo vuelve a leer el SERVIDOR.
                    if (session.isProvisional) {
                        viewModelScope.launch {
                            try {
                                promoverSiYaSeConfirmo(vId, session)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.w(e, "⚠️ [TableCheckout] No se pudo revisar la apertura tras el cobro")
                            }
                        }
                    }
                    alTerminarElCobro()
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    val rechazado = e is TablesRepository.PayCashRejectedException
                    val duda = e is TablesRepository.PayCashSinConfirmarException
                    val aviso = (e as? TablesRepository.PayCashRejectedException)?.let { rechazo ->
                        // D6: la cola ya reintenta sola con un número nuevo cuando es seguro; si aun así llega
                        // aquí, el texto del servidor («La secuencia del dispositivo…») no le dice nada a la cajera.
                        if (rechazo.errorCode == "STALE_DEVICE_SEQUENCE") RECHAZO_POR_NUMERO else rechazo.message
                    } ?: e.message?.takeIf { it.isNotBlank() } ?: "No se pudo registrar el cobro"
                    // D19: tras un rechazo o una duda, el saldo de esta pantalla ya no es de fiar (otro aparato pudo cambiar la
                    // cuenta, o el cobro pudo entrar). En una cuenta del SERVIDOR, Efectivo y Tarjeta esperan una lectura que salga
                    // DESPUÉS (la espera de D92; las que ya viajaban se tiran). En una abierta sin red aquí, el saldo se recalcula
                    // de la cola. Si ni siquiera se pudo guardar, nada cambió: sólo el aviso.
                    val releer = rechazado || duda
                    val esperaLaCuenta = releer && !_state.value.isProvisional
                    if (esperaLaCuenta) {
                        lecturasIniciadas++
                        relecturasSeguidas = 0
                    }
                    _state.update {
                        it.copy(
                            isProcessingCash = false,
                            avisoDelCobro = aviso,
                            // D19 (Codex r1 #5): en la duda el cobro pudo entrar con su propina; no se ofrece otra vez.
                            tipInput = if (duda) "" else it.tipInput,
                            pendienteSinSubir = if (esperaLaCuenta) it.pendienteSinSubir ?: CUENTA_POR_CONFIRMAR else it.pendienteSinSubir,
                            saldoSinRed = if (releer && it.isProvisional) null else it.saldoSinRed,
                        )
                    }
                    alTerminarElCobro()
                    if (releer) loadCheck()
                },
            )
        }
        }.invokeOnCompletion { tableSession.efectivoSinGuardar.decrementAndGet() }
    }

    /**
     * hz:f0b1dac7:D1 (founder «A», 11-dic): cierra en $0.00 una cuenta regalada completa EN VIVO y sin la cola, como el efectivo en
     * línea de ANDROID. Sale sólo con la cuenta releída y la MISMA que vio la cajera (sin propina: sería un cobro, Codex r1 #3). Si el
     * SERVIDOR no contesta, nada queda guardado: el aviso pide tocar otra vez, y el reintento vuelve a leer la cuenta (Codex r4 #1:
     * pudo llegar otra ronda). Sin cambios, sale con la MISMA llave. Si la ve ya cerrada (por este intento o por otro aparato) dice «Esta
     * cuenta ya está cerrada.» sin volver a mandar nada (Codex r5 #2). Va con la caja abierta de esta terminal: si el SERVIDOR ya la
     * cerró, la venta queda aparte, nunca en otro turno (Codex r5 #3).
     */
    private fun cerrarEnCeroEnVivo(vId: String, session: TableSession.Active, epocaAlTocar: Long, cuentaDeLaPantalla: OrderDetail? = null) {
        _state.update { it.copy(isProcessingCash = true, errorMessage = null, avisoDelCobro = null) }
        cobrosIniciados++
        viewModelScope.launch {
            fila.withLock {
                val llavePendiente = cierreSinRespuesta?.takeIf { it.orderId == session.orderId }?.llave
                val motivo = motivoParaNoCobrar(vId, session, BigDecimal.ZERO)
                if (motivo != null) {
                    _state.update { it.copy(isProcessingCash = false, errorMessage = motivo) }
                    alTerminarElCobro()
                    return@launch
                }
                // Codex r7 #2: contra la lista que vio la cajera (la de su pantalla), no contra la que una relectura ya trajo.
                val cambio = cuentaCambioAntesDeCobrar(vId, session, BigDecimal.ZERO, BigDecimal.ZERO, epocaAlTocar, cuentaDeLaPantalla)
                if (cambio != null) {
                    // Codex r4 #1 / r5 #2: cambió, se anuló o ya está cerrada: la llave del intento sin respuesta ya no vale. Cerrada con una
                    // llave pendiente puede ser por ESTE intento: el texto no culpa a otro aparato.
                    // Codex r6 #3: sin red o sin relectura no se sabe nada nuevo: la llave sigue.
                    if (cambio in CUENTA_YA_NO_ES_LA_MISMA) cierreSinRespuesta = null
                    // Codex r7 #3: con un envío sin respuesta, una relectura fallida no puede decir «no se cerró» (pudo cerrarse).
                    val aviso = when {
                        llavePendiente != null && cambio == CUENTA_COBRADA_EN_OTRO_APARATO -> TablesRepository.CUENTA_YA_CERRADA
                        llavePendiente != null && cambio == CIERRE_SIN_CONFIRMAR -> TablesRepository.CIERRE_SIN_RESPUESTA
                        else -> cambio
                    }
                    _state.update { it.copy(isProcessingCash = false, avisoDelCobro = aviso) }
                    if (cambio == SALISTE_DE_LA_CUENTA) releerAlTerminarElCobro = false else alTerminarElCobro()
                    return@launch
                }
                val caja = shiftRepository.cajaParaCerrarEnVivo(vId).getOrElse { e ->
                    _state.update { it.copy(isProcessingCash = false, errorMessage = e.message) }
                    alTerminarElCobro()
                    return@launch
                }
                val llave = llavePendiente ?: UUID.randomUUID().toString()
                // Codex r8 #2: la lista que se validó (la de la pantalla), no la que una relectura trajo después.
                val renglones = (cuentaDeLaPantalla ?: _state.value.check)?.renglones()
                cierreSinRespuesta = null
                repository.cerrarEnCero(vId, session.orderId, llave, caja).fold(
                    onSuccess = { outcome ->
                        _state.update {
                            it.copy(
                                isProcessingCash = false,
                                tipInput = "",
                                notice = "Cuenta cerrada",
                                cashReceipt = CashReceiptSummary(
                                    amount = BigDecimal.ZERO,
                                    tipAmount = BigDecimal.ZERO,
                                    totalAmount = BigDecimal.ZERO,
                                    orderNumber = outcome.orderNumber ?: session.orderNumber,
                                    receiptUrl = outcome.receiptUrl,
                                    autofacturaAvailable = outcome.autofacturaAvailable,
                                    queued = false,
                                    isSettlingPayment = true,
                                    cuenta = cuentaDeLaPantalla ?: it.check,
                                ),
                            )
                        }
                        onPaymentCompleted(BigDecimal.ZERO)
                        alTerminarElCobro()
                    },
                    onFailure = { e ->
                        if (e is CancellationException) throw e
                        val sinRespuesta = e is TablesRepository.CierreSinRespuestaException
                        if (sinRespuesta) cierreSinRespuesta = CierreSinRespuesta(session.orderId, llave, renglones)
                        val aviso = e.message?.takeIf { it.isNotBlank() } ?: TablesRepository.CIERRE_SIN_RESPUESTA
                        _state.update { it.copy(isProcessingCash = false, avisoDelCobro = aviso) }
                        alTerminarElCobro()
                        // Un rechazo (la cuenta debe, ya se cerró, es de otro) se ve al releer; sin respuesta, el botón queda para reintentar.
                        if (!sinRespuesta) loadCheck()
                    },
                )
            }
        }
    }

    /**
     * hz:f0b1dac7:D1 (Codex r5 #1/#2): una relectura (sola o de un toque) de la cuenta de un cierre en $0.00 sin respuesta. Cerrada
     * (por ese intento o por otro aparato), anulada o con otros productos: la llave se tira y el aviso que pedía tocar otra vez se
     * cambia por lo que pasó (el botón pudo desaparecer). Sin cambios, todo sigue igual.
     */
    private fun revisarCierreSinRespuesta(orderId: String, detail: OrderDetail) {
        val pendiente = cierreSinRespuesta?.takeIf { it.orderId == orderId } ?: return
        val aviso = when {
            detail.anulada() -> detail.avisoDeAnulada()
            detail.cobrada() -> TablesRepository.CUENTA_YA_CERRADA
            // Codex r6 #1: también si ya no está en $0.00 (quitaron el descuento) aunque los renglones sean los mismos.
            detail.renglones() != pendiente.renglones || !detail.regaladaCompleta() -> CUENTA_CAMBIO_ANTES_DE_CERRAR
            else -> return
        }
        cierreSinRespuesta = null
        _state.update { if (it.avisoDelCobro == null || it.avisoDelCobro in AVISOS_DE_REINTENTAR) it.copy(avisoDelCobro = aviso) else it }
    }

    /**
     * Un pago (efectivo YA registrado/encolado, o el resultado de un cargo
     * con tarjeta que otra pantalla acaba de completar) reduce lo que falta
     * por cobrar. Al llegar a cero la mesa se libera SOLA — dispara
     * [releaseTable] (que llama al server; el server es quien manda, ver su
     * KDoc). Público — ver KDoc de la clase.
     */
    fun onPaymentCompleted(amount: BigDecimal) {
        val current = _state.value
        val newRemaining = (current.remaining - amount).let { if (it < BigDecimal.ZERO) BigDecimal.ZERO else it }
        val released = newRemaining <= BigDecimal.ZERO
        _state.update { it.copy(remaining = newRemaining, tableReleased = released) }
        tableSession.updateTotal(newRemaining)
        if (released) releaseTable()
    }

    private fun releaseTable() {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        // hz:14c40593:D5 (r1·6, r2·7): una separación que no había subido al cobrar: la mesa la libera el SERVIDOR con el último pago. «Liberar» de
        // aquí se rechazaría (la otra parte todavía debe), también si la separación subió o se rechazó junto con este cobro.
        if (_state.value.separada) return tableSession.clear()
        // Lo que llega tarde sólo toca la MISMA sesión que se cobró (start/open/clear suben la época).
        val epocaDelCobro = tableSession.epoch
        viewModelScope.launch {
            // Termina aunque el cajero cierre el recibo y la pantalla se vaya (Codex r2 #2, D85): antes, cerrar el recibo
            // rápido cancelaba la liberación y dejaba la sesión pegada a una cuenta ya pagada.
            withContext(NonCancellable) {
                repository.clearTable(vId, session.tableId, session.orderId, session.isProvisional).fold(
                    onSuccess = {
                        if (tableSession.epoch == epocaDelCobro) tableSession.clear()
                    },
                    onFailure = { e ->
                        // El server rechaza si queda saldo (p.ej. la propina de un cargo con
                        // tarjeta aún no se refleja) — no es un error para el mesero, es el
                        // server protegiendo contra liberar una mesa que en realidad debe.
                        Timber.w(e, "⚠️ [TableCheckout] clearTable no liberó la mesa todavía (venue=%s, table=%s)", vId, session.tableId)
                        // na286b5f: también tras un 500 o un error inesperado (antes sólo tras un 4xx): si no, «Tu mesa» quedaba
                        // pegada a una cuenta ya pagada. Un fallo de red nunca llega aquí (`clearTable` lo encola y contesta
                        // éxito). Una sola pregunta, de inmediato: reintentar más tarde podía soltar la sesión mientras el mesero
                        // ya abre la siguiente mesa (Codex r3 #5).
                        if (e !is java.io.IOException) {
                            soltarSesionSiSuCuentaYaNoDebe(vId, session, epocaDelCobro)
                        }
                    },
                )
            }
        }
    }

    /**
     * La mesa tiene OTRA cuenta que debe (D85: la que la terminal abrió sin red queda aparte junto a la de otro mesero)
     * y el SERVIDOR no libera la mesa entera. Si ESTA cuenta ya no debe, la sesión se suelta: quedaba pegada a una
     * cuenta pagada («Tu mesa», total $0) aunque la mesa sólo siguiera ocupada por la otra (Codex r1 #2). Se pregunta al
     * SERVIDOR, que manda: si su cuenta todavía debe (p. ej. la propina de una tarjeta aún no se refleja) o no se puede
     * preguntar, la sesión se queda como antes. Sólo suelta la MISMA sesión que se cobró.
     */
    private suspend fun soltarSesionSiSuCuentaYaNoDebe(vId: String, session: TableSession.Active, epocaDelCobro: Long) {
        val detalle = repository.getOrder(vId, session.orderId).getOrNull() ?: return
        if (!detalle.cobrada() && !detalle.anulada()) return // anulada: se juntó con otra mientras se cobraba, y allá quedó el cobro
        if (tableSession.epoch != epocaDelCobro || tableSession.current()?.orderId != session.orderId) return
        Timber.i("🪑 [TableCheckout] %s ya no debe; la mesa sigue con otra cuenta — se suelta la sesión", session.orderId)
        tableSession.clear()
    }

    /** Como en la cuenta: sólo el que se mostró, nunca uno más nuevo. */
    fun consumeNotice(mostrado: String) {
        _state.update { if (it.notice == mostrado) it.copy(notice = null) else it }
    }

    /** D19: la pantalla ya enseñó el desenlace del cobro en efectivo. */
    fun consumeAvisoDelCobro() {
        _state.update { it.copy(avisoDelCobro = null) }
    }

    fun consumeError(mostrado: String) {
        _state.update { if (it.errorMessage == mostrado) it.copy(errorMessage = null) else it }
    }

    /**
     * Cierra la confirmación de recibo — la pantalla la llama tras "Cerrar"/
     * "Compartir". Cuando el cobro SALDÓ la cuenta, [TableCheckoutScreen]
     * retrasa el salto atómico a Tables (ver su KDoc del bug de pantalla en
     * blanco) hasta que esto se llama, para que el mesero SIEMPRE alcance a
     * ver/compartir el recibo antes de que la pantalla se destruya.
     */
    fun consumeCashReceipt() {
        _state.update { it.copy(cashReceipt = null) }
    }

    /**
     * Salir del checkout SIN completar el pago — la sesión NUNCA puede
     * quedarse en PAYING (mismo candado que la referencia de
     * `avoqado-android`, `TableOrderScreen.kt` líneas 857-867): si se queda,
     * una venta retail posterior podría registrarse por error contra la
     * orden de esta mesa. Llamar siempre desde `onNavigateBack`/back físico.
     */
    /**
     * hz:518a5782:D1 «A» (founder, 8-dic): la hoja de descuentos o de cargos ya se cierra mientras guarda, pero de «Cobrar» no se
     * sale con un cambio de la cuenta en camino: el guardado termina con esta pantalla viva, que vuelve a leer la cuenta antes de
     * dejar cobrar (dejar salir abría huecos entre pantallas: volver y cobrar con el total viejo, Codex D1 r1–r2). Mientras,
     * «atrás» lo dice en vez de no hacer nada. Con red mala la petición puede tardar más que su tope de 25 s (espera turno, o
     * escribe en la cola al fallar; Codex r3 #2): si el MESERO lleva [TOPE_DE_ESPERA_AL_GUARDAR_MS] pidiendo salir, sale, y al
     * volver la cuenta se lee de nuevo.
     */
    fun puedeSalir(): Boolean {
        if (_state.value.cambiosEnCamino == 0) {
            pideSalirDesde = null
            return true
        }
        val ahora = reloj()
        val desde = pideSalirDesde ?: ahora.also { pideSalirDesde = it }
        if (ahora - desde >= TOPE_DE_ESPERA_AL_GUARDAR_MS) return true
        _state.update { it.copy(notice = ESPERA_AL_GUARDAR) }
        return false
    }

    /** Cuándo pidió salir por primera vez con un cambio en camino ([puedeSalir]); `null` sin cambios en camino. */
    private var pideSalirDesde: Long? = null

    /** El reloj de [puedeSalir], en ms; las pruebas lo cambian. */
    internal var reloj: () -> Long = { System.nanoTime() / 1_000_000 }

    /** La cuenta se cerró en otro aparato: no hay a qué regresar. Sin sesión, la pantalla salta sola al plano. */
    fun volverAMesas() = tableSession.clear()

    fun onExit() {
        tableSession.current()?.let { session ->
            if (session.mode == TableSession.Mode.PAYING) {
                tableSession.start(session.copy(mode = TableSession.Mode.ORDERING))
            }
        }
    }

    // ── «Por producto» = separar la cuenta (hz:14c40593:D5) ───────────────

    private suspend fun revisarSiSeSepara(venueId: String, session: TableSession.Active) {
        val leida = _state.value.check
        val revisada = separarCuenta.revisar(venueId, session, leida, selloDeLaCuenta)
        val deshacer = separarCuenta.paraDeshacer(venueId, session, leida)
        _state.update { s ->
            s.copy(separable = revisada, deshacer = deshacer, separar = s.separar?.alDia(revisada?.cuenta))
        }
    }

    /** Tocó «Por producto»: se mira la cola otra vez y se abre la hoja; si ya no se puede, debajo sale por qué. */
    fun abrirSeparar() {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        viewModelScope.launch {
            revisarSiSeSepara(vId, session)
            _state.update { s ->
                val cuenta = s.separable?.cuenta?.takeIf { s.motivoParaNoSeparar == null && !cobroEnCurso() } ?: return@update s
                s.copy(separar = HojaDeSeparar(cuenta, sinRed = !s.isOnline || !s.letreroConInternet || !s.servidorContesta))
            }
        }
    }

    fun cerrarSeparar() = _state.update { if (it.separar?.separando == true) it else it.copy(separar = null) }

    /** «Separar y cobrar»: [elegidos] se van a una cuenta nueva y se abre su «Cobrar» ([TableCheckoutState.cuentaNueva]). */
    fun separar(elegidos: Set<String>) {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        if (_state.value.separar?.separando != false || cobroEnCurso()) return
        val epoca = tableSession.epoch
        _state.update { it.copy(separar = it.separar?.copy(separando = true, fallo = null)) }
        empiezaUnCambio()
        soltarLecturas()
        viewModelScope.launch {
            val desenlace = fila.withLock { separarCuenta.separar(vId, session, epoca, _state.value.check, selloDeLaCuenta, elegidos) }
            // Con la cuenta nueva abierta, el cambio no termina: hasta que la pantalla se vuelva a abrir, estos números son de la otra.
            if (desenlace != SepararCuenta.Desenlace.Abierta) terminaUnCambio()
            when (desenlace) {
                SepararCuenta.Desenlace.Abierta -> _state.update { it.copy(separar = null, cuentaNueva = true) }
                is SepararCuenta.Desenlace.NoSePudo -> {
                    _state.update { it.copy(separar = it.separar?.copy(separando = false, fallo = desenlace.motivo)) }
                    loadCheck() // la cuenta pudo cambiar: la hoja enseña la de ahora
                }
                is SepararCuenta.Desenlace.SoloAvisa -> {
                    _state.update { it.copy(separar = null, avisoDelCobro = desenlace.aviso) }
                    loadCheck()
                }
            }
        }
    }

    /** «Deshacer separación»: todo regresa a la cuenta original y se abre su «Cobrar» ([TableCheckoutState.cuentaNueva]). */
    fun deshacer() {
        if (_state.value.let { it.deshacer != null && it.motivoParaNoDeshacer == null }) volverALaOriginal(separarCuenta::deshacer)
    }

    /** «Juntar cuentas», en la ventana de que ya no se puede deshacer. */
    fun juntarConLaOriginal() = volverALaOriginal(separarCuenta::juntarConLaOriginal)

    fun cerrarNoSePudoDeshacer() = _state.update { it.copy(noSePudoDeshacer = null) }

    private fun volverALaOriginal(pedir: suspend (String, TableSession.Active, Long, OrderDetail?) -> SepararCuenta.Desenlace?) {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        if (_state.value.let { it.cambiosEnCamino > 0 || it.saldoPorConfirmar } || cobroEnCurso()) return
        val epoca = tableSession.epoch
        _state.update { it.copy(deshaciendo = true, noSePudoDeshacer = null) }
        empiezaUnCambio()
        soltarLecturas()
        viewModelScope.launch {
            val desenlace = fila.withLock { pedir(vId, session, epoca, _state.value.check) }
            if (desenlace == SepararCuenta.Desenlace.Abierta) { // como en [separar]: el cambio no termina
                _state.update { it.copy(cuentaNueva = true) }
                return@launch
            }
            terminaUnCambio()
            _state.update {
                it.copy(
                    deshaciendo = false,
                    noSePudoDeshacer = desenlace as? SepararCuenta.Desenlace.NoSePudo,
                    avisoDelCobro = (desenlace as? SepararCuenta.Desenlace.SoloAvisa)?.aviso ?: it.avisoDelCobro,
                )
            }
            loadCheck()
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // Fase 1 (2026-08-03) — APPLY_DISCOUNT. Vive aquí (no en TableOrderScreen)
    // porque afecta el TOTAL que se está por cobrar — su lugar natural es
    // "Cobrar", donde el mesero ya está viendo los números exactos.
    // ══════════════════════════════════════════════════════════════════

    private val _availableDiscounts = MutableStateFlow<List<AvailableDiscount>>(emptyList())
    val availableDiscounts: StateFlow<List<AvailableDiscount>> = _availableDiscounts.asStateFlow()

    private val _isLoadingDiscounts = MutableStateFlow(false)
    val isLoadingDiscounts: StateFlow<Boolean> = _isLoadingDiscounts.asStateFlow()

    private val _isApplyingDiscount = MutableStateFlow(false)
    val isApplyingDiscount: StateFlow<Boolean> = _isApplyingDiscount.asStateFlow()

    /**
     * D2 (17-nov): por qué la ÚLTIMA carga del catálogo falló, para que [DiscountPickerSheet] no diga «No hay descuentos» cuando
     * en realidad no se pudo preguntar. `null` = la última carga salió bien (o todavía no hay). El «sin conexión» sale de ESA
     * petición ([esFallaDeRedEnMesas]), nunca de una bandera de red.
     */
    private val _discountsLoadError = MutableStateFlow<String?>(null)
    val discountsLoadError: StateFlow<String?> = _discountsLoadError.asStateFlow()

    /** D2 (Codex r1): número de la carga vigente; sólo ella escribe lista, aviso y «cargando» (abrir, cerrar y reabrir deja dos en vuelo). */
    private var cargaDeDescuentos = 0L

    /**
     * Catálogo del venue — lectura ONLINE pura, sin equivalente offline (no
     * hay forma de saber qué descuentos aplican sin preguntarle al server).
     * Solo alcanzable con el cheque ya cargado (`state.isProvisional` en
     * falso) — [com.jaac.avoqado_tpv.features.tables.presentation.DiscountPickerSheet]
     * respeta esa guarda antes de llamar esto.
     */
    /** D2: la CAJERA tocó «Entendido» en el aviso de «no pudimos confirmar el descuento». */
    fun cerrarAvisoDelDescuento() {
        _state.update { it.copy(descuentoSinConexion = null) }
    }

    fun loadAvailableDiscounts() {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        if (session.isProvisional) return
        val miCarga = ++cargaDeDescuentos
        viewModelScope.launch {
            _isLoadingDiscounts.value = true
            repository.getAvailableDiscounts(vId, session.orderId).fold(
                onSuccess = { discounts ->
                    if (miCarga != cargaDeDescuentos) return@fold
                    _availableDiscounts.value = discounts
                    _discountsLoadError.value = null
                    _isLoadingDiscounts.value = false
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    if (miCarga != cargaDeDescuentos) return@fold
                    _isLoadingDiscounts.value = false
                    // Antes iba a `errorMessage`, que con la cuenta ya cargada no se pinta: sólo quedaba el «No hay» de la hoja.
                    _discountsLoadError.value = if (esFallaDeRedEnMesas(e)) {
                        "Sin conexión: la lista de descuentos necesita internet."
                    } else {
                        "No se pudieron cargar los descuentos."
                    }
                },
            )
        }
    }

    /**
     * Aplica un descuento del catálogo — online-first, se encola
     * (`APPLY_DISCOUNT`) si no hay red (ver KDoc de
     * [TablesRepository.applyDiscount]). Al aplicarse online refresca el
     * cheque para que [TableCheckoutState.check]/[TableCheckoutState.remaining]
     * reflejen el nuevo total de inmediato.
     */
    fun applyDiscount(discountId: String) {
        // D2 (hz:2a215c44:D2): el ámbito viene de la lista que la CAJERA tiene en pantalla; fuera de ella, como antes (de cuenta).
        val deCuenta = _availableDiscounts.value.firstOrNull { it.id == discountId }?.deCuenta ?: true
        val vistos = _state.value.check?.items?.map { it.id }
        val localOrderId = tableSession.current()?.localOrderId
        cambiarElImporte(_isApplyingDiscount) { vId, orderId ->
            repository.applyDiscount(vId, orderId, discountId, deCuenta, vistos, localOrderId).fold(
                onSuccess = { outcome ->
                    _isApplyingDiscount.value = false
                    terminaUnCambio()
                    _state.update {
                        it.copy(
                            notice = if (outcome.queued) {
                                "Sin conexión — descuento guardado; se sincronizará solo"
                            } else {
                                "Descuento aplicado"
                            },
                        )
                    }
                    cuentaPorConfirmar(releerYa = !outcome.queued)
                },
                onFailure = { e ->
                    _isApplyingDiscount.value = false
                    terminaUnCambio()
                    if (e is CancellationException) throw e
                    _state.update {
                        if (e is TablesRepository.ScopedDiscountRequiresConnectionException) {
                            it.copy(descuentoSinConexion = e.message)
                        } else {
                            it.copy(errorMessage = (e as? BackendHttpException)?.message ?: "No se pudo aplicar el descuento")
                        }
                    }
                    cuentaPorConfirmar(releerYa = false)
                },
            )
        }
    }

    /**
     * hz:3f9045b4:D3: el cupón tecleado. Sólo en línea y con la cuenta al día, y nunca se encola: el SERVIDOR lo valida contra SU cuenta,
     * así que algo propio sin subir (o una mesa que todavía no existe allá) daría un descuento sobre otra cosa.
     */
    fun applyCoupon(codigo: String) {
        val limpio = codigo.trim().uppercase()
        val s = _state.value
        val session = tableSession.current() ?: return
        // Antes de entrar a [cambiarElImporte]: ahí este cupón ya cuenta como cambio en camino.
        val freno = when {
            !s.isOnline -> CUPON_SIN_RED
            session.isProvisional || s.cambiosEnCamino > 0 -> CUENTA_SE_ACTUALIZA
            else -> null
        }
        if (freno != null) {
            _state.update { it.copy(errorMessage = freno) }
            return
        }
        cambiarElImporte(_isApplyingDiscount) { vId, orderId ->
            val pendiente = pendienteDeSubirSeguro(vId, session)
            if (pendiente != null) {
                _isApplyingDiscount.value = false
                terminaUnCambio()
                // «cóbrala cuando se sincronicen» no es lo que estaba haciendo.
                val texto = if (pendiente == CAMBIOS_SIN_SINCRONIZAR) TablesRepository.CAMBIO_POR_SINCRONIZAR else pendiente
                _state.update { it.copy(errorMessage = texto) }
                return@cambiarElImporte
            }
            repository.applyCoupon(vId, orderId, limpio).fold(
                onSuccess = {
                    _isApplyingDiscount.value = false
                    terminaUnCambio()
                    _state.update { it.copy(notice = "Cupón aplicado") }
                    cuentaPorConfirmar(releerYa = true)
                },
                onFailure = { e ->
                    _isApplyingDiscount.value = false
                    terminaUnCambio()
                    if (e is CancellationException) throw e
                    val motivo = (e as? BackendHttpException)?.message
                        ?: (e as? TablesRepository.CuponSinConfirmarException)?.message
                        ?: "No se pudo aplicar el cupón"
                    _state.update { it.copy(errorMessage = motivo) }
                    cuentaPorConfirmar(releerYa = false)
                },
            )
        }
    }

    private val _isRemovingDiscount = MutableStateFlow(false)
    val isRemovingDiscount: StateFlow<Boolean> = _isRemovingDiscount.asStateFlow()

    /**
     * Quita un descuento YA aplicado — paridad Android 2026-08-06
     * (`paridad-android-tpv.md`, Hallazgo #4). SIEMPRE online, NUNCA se
     * encola (ver KDoc de [TablesRepository.removeDiscount]) — a diferencia
     * de [applyDiscount], que sí tiene equivalente offline. Un intento sin
     * red no falla en silencio ni se disfraza de "guardado": se propaga
     * [TablesRepository.RemoveDiscountRequiresConnectionException] con un
     * mensaje explícito por el snackbar compartido, la misma superficie que
     * ya usa la cortesía de artículo puntual (mismo tipo de asimetría).
     */
    fun removeDiscount(orderDiscountId: String) {
        cambiarElImporte(_isRemovingDiscount) { vId, orderId ->
            repository.removeDiscount(vId, orderId, orderDiscountId).fold(
                onSuccess = {
                    _isRemovingDiscount.value = false
                    terminaUnCambio()
                    _state.update { it.copy(notice = "Descuento quitado") }
                    cuentaPorConfirmar(releerYa = true)
                },
                onFailure = { e ->
                    _isRemovingDiscount.value = false
                    terminaUnCambio()
                    if (e is CancellationException) throw e
                    _state.update {
                        it.copy(
                            errorMessage = when (e) {
                                is TablesRepository.RemoveDiscountRequiresConnectionException -> e.message
                                is BackendHttpException -> e.message
                                else -> "No se pudo quitar el descuento"
                            },
                        )
                    }
                    cuentaPorConfirmar(releerYa = false)
                },
            )
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // Fase 3 (2026-08-03) — APPLY_SERVICE_CHARGE. Vive aquí, no en
    // TableOrderViewModel, por el MISMO motivo que APPLY_DISCOUNT arriba:
    // suma al TOTAL que se está por cobrar — su lugar natural es "Cobrar".
    // Manual override del auto-apply por comensales (ServiceCharge.autoApplyMinCovers).
    // ══════════════════════════════════════════════════════════════════

    private val _availableServiceCharges = MutableStateFlow<List<AvailableServiceCharge>>(emptyList())
    val availableServiceCharges: StateFlow<List<AvailableServiceCharge>> = _availableServiceCharges.asStateFlow()

    private val _isLoadingServiceCharges = MutableStateFlow(false)
    val isLoadingServiceCharges: StateFlow<Boolean> = _isLoadingServiceCharges.asStateFlow()

    private val _isApplyingServiceCharge = MutableStateFlow(false)
    val isApplyingServiceCharge: StateFlow<Boolean> = _isApplyingServiceCharge.asStateFlow()

    /** D2: igual que [discountsLoadError], para [ServiceChargePickerSheet] («Este venue no tiene cargos…» sólo si de verdad no hay). */
    private val _serviceChargesLoadError = MutableStateFlow<String?>(null)
    val serviceChargesLoadError: StateFlow<String?> = _serviceChargesLoadError.asStateFlow()

    /** D2 (Codex r1): como [cargaDeDescuentos], para los cargos por servicio. */
    private var cargaDeCargos = 0L

    /**
     * Catálogo del venue — lectura ONLINE pura (ver KDoc de
     * [TablesRepository.getAvailableServiceCharges]). Mismo guard que
     * [loadAvailableDiscounts]: solo alcanzable con el cheque ya cargado.
     */
    fun loadAvailableServiceCharges() {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        if (session.isProvisional) return
        val miCarga = ++cargaDeCargos
        viewModelScope.launch {
            _isLoadingServiceCharges.value = true
            repository.getAvailableServiceCharges(vId).fold(
                onSuccess = { charges ->
                    if (miCarga != cargaDeCargos) return@fold
                    _availableServiceCharges.value = charges
                    _serviceChargesLoadError.value = null
                    _isLoadingServiceCharges.value = false
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    if (miCarga != cargaDeCargos) return@fold
                    _isLoadingServiceCharges.value = false
                    _serviceChargesLoadError.value = if (esFallaDeRedEnMesas(e)) {
                        "Sin conexión: la lista de cargos por servicio necesita internet."
                    } else {
                        "No se pudieron cargar los cargos por servicio."
                    }
                },
            )
        }
    }

    /**
     * Aplica un cargo por servicio del catálogo — online-first, se encola
     * (`APPLY_SERVICE_CHARGE`) si no hay red (ver KDoc de
     * [TablesRepository.applyServiceCharge]). Al aplicarse online refresca el
     * cheque para que el total/restante reflejen el cargo de inmediato — mismo
     * patrón que [applyDiscount].
     */
    fun applyServiceCharge(serviceChargeId: String) {
        cambiarElImporte(_isApplyingServiceCharge) { vId, orderId ->
            repository.applyServiceCharge(vId, orderId, serviceChargeId).fold(
                onSuccess = { outcome ->
                    _isApplyingServiceCharge.value = false
                    terminaUnCambio()
                    _state.update {
                        it.copy(
                            notice = if (outcome.queued) {
                                "Sin conexión — cargo por servicio guardado; se sincronizará solo"
                            } else {
                                "Cargo por servicio aplicado"
                            },
                        )
                    }
                    cuentaPorConfirmar(releerYa = !outcome.queued)
                },
                onFailure = { e ->
                    _isApplyingServiceCharge.value = false
                    terminaUnCambio()
                    if (e is CancellationException) throw e
                    _state.update { it.copy(errorMessage = (e as? BackendHttpException)?.message ?: "No se pudo aplicar el cargo por servicio") }
                    cuentaPorConfirmar(releerYa = false)
                },
            )
        }
    }

    private val _isRemovingServiceCharge = MutableStateFlow(false)
    val isRemovingServiceCharge: StateFlow<Boolean> = _isRemovingServiceCharge.asStateFlow()

    /**
     * Quita un cargo por servicio YA aplicado — cierra el ÚLTIMO hueco de
     * paridad con Android (`paridad-android-tpv.md`, Hallazgo #4,
     * 2026-08-06; avoqado-server commit `a0470a74` montó la ruta DELETE bajo
     * `/tpv`). SIEMPRE online, NUNCA se encola (ver KDoc de
     * [TablesRepository.removeServiceCharge]) — mismo patrón exacto que
     * [removeDiscount] arriba: no hay intent `REMOVE_SERVICE_CHARGE` en el
     * contrato de 14 tipos, así que un intento sin red no falla en silencio
     * ni se disfraza de "guardado" — se propaga
     * [TablesRepository.RemoveServiceChargeRequiresConnectionException] con
     * un mensaje explícito por el snackbar compartido.
     */
    fun removeServiceCharge(orderServiceChargeId: String) {
        cambiarElImporte(_isRemovingServiceCharge) { vId, orderId ->
            repository.removeServiceCharge(vId, orderId, orderServiceChargeId).fold(
                onSuccess = {
                    _isRemovingServiceCharge.value = false
                    terminaUnCambio()
                    _state.update { it.copy(notice = "Cargo por servicio quitado") }
                    cuentaPorConfirmar(releerYa = true)
                },
                onFailure = { e ->
                    _isRemovingServiceCharge.value = false
                    terminaUnCambio()
                    if (e is CancellationException) throw e
                    _state.update {
                        it.copy(
                            errorMessage = when (e) {
                                is TablesRepository.RemoveServiceChargeRequiresConnectionException -> e.message
                                is BackendHttpException -> e.message
                                else -> "No se pudo quitar el cargo por servicio"
                            },
                        )
                    }
                    cuentaPorConfirmar(releerYa = false)
                },
            )
        }
    }
}

private val COBROS_POR_SUBIR =
    setOf(MESA_COBRO_SIN_SINCRONIZAR, MESA_COBRO_POR_REVISAR, TARJETA_REGISTRANDOSE, TARJETA_SUBIENDOSE, TARJETA_SIN_REGISTRAR)

/** hz:14c40593:D5: por qué «Tarjeta» espera en una cuenta separada que el SERVIDOR no ha confirmado. */
internal const val ESPERA_LA_SEPARACION = "Espera a que se confirme la separación"

/** «Partes iguales»: entre cuántas personas se puede dividir. */
internal val PARTES = 2..20

/** D6: lo que ve la cajera si el efectivo de Mesas se rechaza por número (la cola no pudo renumerarlo con seguridad). */
internal const val RECHAZO_POR_NUMERO =
    "No se registró el cobro: la terminal perdió su numeración (¿se reinstaló la app?). Avisa al gerente: queda en «Acciones rechazadas» de Mesas."

/** hz:0e9fdf20:D12: los dos errores que pone la lectura de la cuenta; la siguiente que sí llega borra éstos y ningún otro. */
private const val NO_SE_PUDO_CARGAR = "No se pudo cargar la cuenta"
private const val SIN_SUCURSAL = "No hay sucursal configurada en esta terminal"

/** D92: se mandó un cambio de dinero (descuento o cargo) y la cuenta todavía no se vuelve a leer: no se cobra con la de antes. */
internal const val CUENTA_POR_CONFIRMAR =
    "Falta confirmar el último cambio de esta cuenta: se cobra en cuanto la terminal la vuelva a leer."

/** D86 (Codex r1 #4): cada cuánto se vuelve a leer una cuenta con algo propio sin subir. */
internal const val RELECTURA_MS = 5_000L

/** D86: tope de relecturas automáticas seguidas (2 min); después, «Reintentar» o la vuelta de la red. */
internal const val MAX_RELECTURAS = 24

/** D49: lo más que el efectivo espera la relectura de la cuenta antes de cobrar con lo último que vio. */
internal const val RELECTURA_ANTES_DE_COBRAR_MS = 3_000L

/** D1: espera tras un aviso del SERVIDOR antes de releer (una ronda manda un aviso por renglón). Igual que el plano. */
internal const val RELECTURA_POR_AVISO_MS = 800L

/** ¿El SERVIDOR avisa que otro aparato cambió la cuenta de [sesion]? Reasignar la mesa sólo avisa de la MESA (hz:d9cc7052:D2, Codex r3 #2). */
internal fun SocketEvent.cambiaLaCuentaDe(sesion: TableSession.Active): Boolean = when (this) {
    is SocketEvent.OrderUpdated -> orderId == sesion.orderId
    is SocketEvent.OrderStatusChanged -> orderId == sesion.orderId
    is SocketEvent.PaymentCompleted -> orderId == sesion.orderId
    is SocketEvent.TableStatusChange -> tableId == sesion.tableId
    else -> false
}

/** hz:f0b1dac7:D1 (Codex r3 #5): el cierre en $0.00 no sale sin la relectura; con red lenta la espera, hasta casi el tope de la red. */
internal const val RELECTURA_ANTES_DE_CERRAR_MS = 20_000L

internal const val CUENTA_ANULADA_EN_OTRO_APARATO = "Esta cuenta se canceló en otro aparato: no se cobró."
internal const val CUENTA_COBRADA_EN_OTRO_APARATO = "Esta cuenta ya se cobró en otro aparato: no se cobró otra vez."
internal const val SALISTE_DE_LA_CUENTA = "Saliste de la cuenta antes de cobrar: no se cobró."
internal const val OTRO_COBRO_EN_CURSO =
    "Otro cobro de esta cuenta está en curso (por ejemplo, un QR): no se cobró. Cuando termine, vuelve a abrir la cuenta."

/** D49: anulada en el SERVIDOR (conserva sus importes). */
internal fun OrderDetail.anulada(): Boolean = status == "CANCELLED" || status == "DELETED"

/**
 * hz:f0b1dac7:D1: una cuenta con productos cuyo TOTAL es $0.00 (una cortesía o un descuento se la comieron toda), sin cobrar ni anular.
 * Es el TOTAL, no lo que falta (Codex r1 #2): un saldo apartado por otro cobro en curso, o una cuenta ya pagada, también dejan lo que
 * falta en 0 sin estar regaladas. Igual que Mesas de ANDROID (`totalDelCheque == 0`).
 */
internal fun OrderDetail.regaladaCompleta(): Boolean =
    items.isNotEmpty() && total.signum() == 0 && !anulada() && !cobrada()

/** hz:f0b1dac7:D1: lo que la cajera vio (renglón y cantidad), para no cerrar una ronda que llegó después. */
private fun OrderDetail.renglones(): List<Pair<String, Int>> = items.map { it.id to it.quantity }.sortedBy { it.first }

internal const val CIERRE_SIN_CONFIRMAR = "No se pudo confirmar la cuenta con el servidor: no se cerró. Intenta de nuevo."

/** hz:80ad6cb1:D2 (Codex c-plan-b #5): la cajera cambió lo que iba a cobrar mientras «Tarjeta» revisaba la cuenta. */
internal const val SISTEMA_DE_PAGOS_NO_SE_PREPARO =
    "El sistema de pagos no se pudo preparar: toca «Tarjeta» otra vez en un momento o reinicia la terminal."
internal const val SISTEMA_DE_PAGOS_PREPARANDOSE = "El sistema de pagos se está preparando: toca «Tarjeta» otra vez en un momento."
/** hz:d0449812:D1: se tocó «Efectivo» o «Tarjeta» con el importe de antes de cambiar cómo se divide. */
internal const val DIVISION_CAMBIO = "Cambió lo que se va a cobrar: revisa el importe y toca otra vez."
internal const val SELECCION_CAMBIO = "Cambiaste lo que se va a cobrar mientras se revisaba la cuenta: revisa y toca «Tarjeta» otra vez."

/** hz:80ad6cb1:D2 (dirección B): «Tarjeta» no sale sin confirmar con el SERVIDOR lo que falta. */
internal const val TARJETA_SIN_CONFIRMAR =
    "No se pudo confirmar la cuenta con el servidor: no se cobró con tarjeta. Revisa la conexión e intenta de nuevo."
internal const val CUENTA_CAMBIO_ANTES_DE_CERRAR = "La cuenta cambió: revísala antes de cerrarla. No se cerró."

/** hz:f0b1dac7:D1 (Codex r6 #3): la relectura dice que la cuenta del cierre sin respuesta ya no es la misma: su llave ya no vale. */
private val CUENTA_YA_NO_ES_LA_MISMA = setOf(CUENTA_CAMBIO_ANTES_DE_CERRAR, CUENTA_ANULADA_EN_OTRO_APARATO, CUENTA_JUNTADA, CUENTA_COBRADA_EN_OTRO_APARATO)

/** hz:f0b1dac7:D1 (Codex r6 #2): los avisos que piden tocar otra vez; una relectura que sabe en qué quedó los reemplaza. */
private val AVISOS_DE_REINTENTAR = setOf(TablesRepository.CIERRE_SIN_RESPUESTA, CIERRE_SIN_CONFIRMAR, CUENTA_EN_CERO_SIN_RED)
internal const val CUENTA_EN_CERO_SIN_RED = "Esta cuenta está en \$0.00: ciérrala cuando vuelva la conexión."

/** hz:80ad6cb1:D2 (r4 #3): «Monto a cobrar» acepta pesos con hasta dos decimales («12», «12.5», «+12.50», « 12 »); vacío también (aún no teclea). */
internal fun montoConCentavos(texto: String): Boolean = MONTO_CON_CENTAVOS.matches(texto.trim())

private val MONTO_CON_CENTAVOS = Regex("""\+?\d*(\.\d{0,2})?""")

/** D49: ya cobrada por completo. */
internal fun OrderDetail.cobrada(): Boolean = paymentStatus == "PAID" || status == "COMPLETED"

internal const val CUENTA_YA_COBRADA = "Esta cuenta ya está cobrada."
internal const val CUENTA_JUNTADA = "Esta cuenta ya se juntó con otra. Búscala en el plano de mesas y sigue ahí."

/** hz:14c40593:D5: lo que se dice al cobrar una que ya no existe. Aparte de [porQueSeCerro]: aquí importa que NO se cobró. */
private fun OrderDetail.avisoDeAnulada() = if (juntadaCon != null) CUENTA_JUNTADA else CUENTA_ANULADA_EN_OTRO_APARATO

/** hz:14c40593:D5 (H41): el mismo texto del POS de ANDROID. */
internal fun textoDeCobroEnOtraCuenta(folio: String?) = "El cobro quedó en ${if (folio.isNullOrBlank()) "otra cuenta" else "la cuenta #$folio"}. Ábrela desde el plano."

/**
 * Por qué el SERVIDOR ya no le acepta nada: otro aparato la cobró, la juntó o la canceló. `null` = todavía se le agrega, también a la que
 * se cerró sin cobrarse: la ronda la reabre.
 */
internal fun OrderDetail.porQueSeCerro(): String? = when {
    anulada() -> if (juntadaCon != null) CUENTA_JUNTADA else if (mergedIntoOrderId != null) "Esta cuenta se juntó con otra." else "Esta cuenta se canceló."
    paymentStatus == "PAID" -> CUENTA_YA_COBRADA
    else -> null
}

/** D49 (Codex r2 #1): lo que de verdad falta: nada si está anulada o cobrada, aunque el SERVIDOR conserve sus importes. */
internal fun saldoDeLaCuenta(detail: OrderDetail): BigDecimal =
    if (detail.anulada() || detail.cobrada()) BigDecimal.ZERO else detail.amountLeft ?: detail.total

/** hz:d0449812:D1: lo que la cuenta lleva cobrado, sin propina; una devolución resta (el SERVIDOR la manda en negativo). */
private fun OrderDetail.cobradoSinPropina(): BigDecimal =
    payments.filter { it.status == "COMPLETED" }.fold(BigDecimal.ZERO) { suma, pago -> suma + pago.amount }

/** D49: pesos a centavos con el mismo redondeo con que el efectivo sube a la cola (`TablesRepository.toCents`). */
private fun BigDecimal.enCentavos(): Long = movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()

/** Pesos con dos decimales y signo, para los avisos (`$45.00`). */

/** hz:518a5782:D1 «A»: el aviso de «atrás» con un descuento o un cargo de la cuenta todavía guardándose. */
internal const val ESPERA_AL_GUARDAR = "Espera: se está guardando el cambio de la cuenta."

/** hz:518a5782:D1 (Codex r3 #2): pasado este tiempo pidiendo salir, «atrás» sale aunque el cambio siga guardándose. */
internal const val TOPE_DE_ESPERA_AL_GUARDAR_MS = 30_000L
