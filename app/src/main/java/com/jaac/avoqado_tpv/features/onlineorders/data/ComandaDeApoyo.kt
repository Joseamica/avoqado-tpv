package com.jaac.avoqado_tpv.features.onlineorders.data

import android.os.SystemClock
import com.jaac.avoqado_tpv.features.cobropropio.MotorDelProceso
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.printer.ComandaNoEmpezada
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.math.BigDecimal
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext

/** Qué pasó al intentar la comanda en ESTE aparato. */
enum class ResultadoDeComanda {
    /** Salió el papel (y se pidió confirmarla). */
    IMPRESA,

    /** Otra caja ganó el reclamo, no se pudo reclamar (sin red, error) o no hay nada que preparar (D7): aquí no se imprime. */
    OTRA_CAJA,

    /** Aquí no salió: sin impresora o la impresora falló. */
    NO_SALIO,

    /** El SERVIDOR no le presta la comanda a quien tiene la sesión (403): aquí no sale y nadie la apartó (hz:a5bfc2b4:D1). */
    SIN_PERMISO,

    /**
     * D661 · Ruling 50: esperó tanto la impresora que su reclamo ya iba a vencer: no salió ni un renglón y no se confirma. Sin descanso:
     * el siguiente sondeo la vuelve a reclamar (el SERVIDOR la niega si se está devolviendo, o la da como «POSIBLE REPETIDA»).
     */
    RECLAMO_VENCIDO,
}

/**
 * La comanda de un folio ya cobrado (P4, decisión 18 del diseño): un APOYO que nadie vigila. Lo que cuenta es «Por entregar».
 *
 * Reclama (`print/claim`: si otra caja ya la imprime, ésta no), imprime y confirma (`print/confirm`) SÓLO si el papel salió — al
 * revés del defecto de `MenuViewModel.printFullComanda`, que daba la comanda por impresa aunque fallara. Sin impresora, con el
 * reclamo perdido o con el papel fallido no hace nada más: el folio sigue en «Por entregar» y el reclamo vence solo en el SERVIDOR.
 *
 * D661: también la de un pedido pagado con tarjeta en línea (la pide [VigiaDeFolios] de una lectura fresca). Ruling 9: el reclamo es
 * «al menos una vez»; si se concede sobre otro que venció sin confirmarse, arriba sale «POSIBLE REPETIDA» (en cualquier reclamo, porque
 * esta caja se lo dice al SERVIDOR en todos, Ruling 37). Reclamo, papel y confirmación corren sin cancelarse: cerrar la pantalla o la
 * actividad a media impresión no deja un papel sin confirmar. Y en un hilo de E/S, la pida quien la pida: el papel es bloqueante (en la
 * Nexgo espera la respuesta de su SDK sin tope) y nunca detiene el hilo de quien la pidió.
 *
 * Constructor primario `internal` (con el reloj monótono) para las pruebas; el que usa Hilt es el secundario.
 */
@Singleton
class ComandaDeApoyo internal constructor(
    private val folios: FoliosRepository,
    private val impresora: PrinterManager,
    /** Dónde corre todo, papel incluido (bloqueante): E/S. Las pruebas del vigía lo dejan en su hilo para medir con su reloj. */
    private val hilo: CoroutineContext = Dispatchers.IO,
    /** ¿Un cobro tiene ahora el lector de tarjetas? ([esperarAlLector]). Con tope propio: nunca se queda en «sí». */
    private val lectorEnUso: () -> Boolean = { false },
    /** Reloj MONÓTONO (no salta si cambian la hora del aparato): de él sale la edad del reclamo (Ruling 50). */
    private val monotonico: () -> Long = SystemClock::elapsedRealtime,
) {
    @Inject
    constructor(folios: FoliosRepository, impresora: PrinterManager, libreta: PaymentAttemptLedger, motor: dagger.Lazy<MotorDelProceso>) :
        this(folios, impresora, lectorEnUso = { libreta.hayVentaConElLector() || motor.get().hayVentaConElLector() })

    /**
     * (negocio, pedido) cuyo papel ya salió aquí → si el SERVIDOR contestó su confirmación. En memoria y con tope: reiniciar la app lo
     * olvida, y entonces sale otra con «POSIBLE REPETIDA» (hz:a5bfc2b4:D1).
     */
    private val salieronAqui = object : LinkedHashMap<Pair<String, String>, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Boolean>?) = size > TOPE_DE_SALIERON
    }

    /** ¿Esta terminal tiene impresora? (un modelo sin impresora no lee ningún pedido para su comanda). */
    fun puedeImprimir(): Boolean = impresora.isPrinterAvailable()

    /**
     * 🔴 hz:a5bfc2b4:D1: esta comanda sale sola, también con un cobro abierto. La N86 lee la tarjeta y mueve la impresora por el mismo chip:
     * imprimir con el lector esperando lo congeló ~33 s (23-dic): no leía tarjetas y el papel salió a medias. La comanda espera a que el
     * cobro suelte el lector; el lector, a que acabe el papel que ya va saliendo (`AngelPaySdkGateway.esperarElPapel`).
     */
    private suspend fun esperarAlLector() {
        while (lectorEnUso()) delay(PAUSA_DEL_LECTOR_MS)
    }

    /**
     * [edadMaximaDelReclamo] (D661 · Ruling 50): con él, si al quedar libre la impresora el reclamo ya tiene esa edad, no se imprime
     * ([ResultadoDeComanda.RECLAMO_VENCIDO]). Lo pasa sólo quien tiene un siguiente sondeo que la vuelve a pedir ([VigiaDeFolios]); sin
     * él (la comanda de un folio pagado en caja) sale como siempre: nadie más la pediría.
     */
    suspend fun intentar(
        venueId: String,
        folio: ComandaDeFolio,
        edadMaximaDelReclamo: Long? = null,
    ): ResultadoDeComanda {
        esperarAlLector() // antes de reclamarla: mientras tanto la puede sacar otra caja, y si se cierra la sesión se deja de esperar
        return reclamarEImprimir(venueId, folio, edadMaximaDelReclamo)
    }

    private suspend fun reclamarEImprimir(
        venueId: String,
        folio: ComandaDeFolio,
        edadMaximaDelReclamo: Long?,
    ): ResultadoDeComanda = withContext(NonCancellable + hilo) {
        if (!impresora.isPrinterAvailable()) return@withContext ResultadoDeComanda.NO_SALIO
        // hz:3a184f5b:D7: un folio de puros paquetes de clases no tiene comanda; ni se reclama.
        val renglones = folio.renglonesDeCocina()
        if (renglones.isEmpty()) return@withContext ResultadoDeComanda.OTRA_CAJA
        // Ruling 50: la edad se cuenta desde ANTES de pedir el reclamo (el SERVIDOR lo concede después): nunca se queda corta.
        val pedidoEn = monotonico()
        fun reclamoVigente() = edadMaximaDelReclamo == null || monotonico() - pedidoEn < edadMaximaDelReclamo
        val reclamo = folios.reclamarImpresion(venueId, folio.orderId).getOrElse { e ->
            // Un 403 no es «la sacó otra caja»: con esta sesión el papel no sale aquí.
            val sinPermiso = (e as? BackendHttpException)?.statusCode == 403
            return@withContext if (sinPermiso) ResultadoDeComanda.SIN_PERMISO else ResultadoDeComanda.OTRA_CAJA
        }
        if (!reclamo.reclamado) return@withContext ResultadoDeComanda.OTRA_CAJA
        // La vuelve a pedir porque su confirmación se perdió: se confirma sin sacar otro papel.
        val pedido = venueId to folio.orderId
        if (synchronized(salieronAqui) { pedido in salieronAqui }) {
            confirmar(pedido)
            return@withContext ResultadoDeComanda.IMPRESA
        }
        var papel: Result<Unit>
        do {
            esperarAlLector()
            papel = try {
                impresora.printKitchenTicket(
                    orderNumber = folio.orderNumber,
                    orderItems = renglones,
                    cliente = folio.nombre,
                    notaDelPedido = folio.nota,
                    esComandaDeFolio = true,
                    posibleRepetida = reclamo.posibleRepetida,
                    // Justo antes de arrancar el papel: el cobro aparta el lector y luego espera a la impresora, así que uno de los dos ve al otro.
                    sigueVigente = { reclamoVigente() && !lectorEnUso() },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        } while (papel.exceptionOrNull() is ComandaNoEmpezada && reclamoVigente())
        if (papel.exceptionOrNull() is ComandaNoEmpezada) {
            Timber.w("🧾 [Folios] La comanda de %s esperó la impresora y su reclamo ya casi vence: no sale", folio.orderNumber)
            return@withContext ResultadoDeComanda.RECLAMO_VENCIDO
        }
        if (papel.isFailure) {
            Timber.w(papel.exceptionOrNull(), "🧾 [Folios] La comanda de %s no salió: el folio sigue en «Por entregar»", folio.orderNumber)
            return@withContext ResultadoDeComanda.NO_SALIO
        }
        synchronized(salieronAqui) { salieronAqui[pedido] = false }
        confirmar(pedido)
        ResultadoDeComanda.IMPRESA
    }

    /**
     * Vuelve a confirmar las de [venueId] que salieron aquí y se quedaron sin respuesta. A la primera que otra vez no la tiene, las demás
     * esperan a la siguiente vuelta: con el SERVIDOR colgado no se espera una por una (hz:a5bfc2b4:D1).
     */
    suspend fun confirmarPendientes(venueId: String) {
        val pendientes = synchronized(salieronAqui) { salieronAqui.filter { (pedido, contestada) -> pedido.first == venueId && !contestada }.keys }
        for (pedido in pendientes) if (!confirmar(pedido)) return
    }

    /** true = el SERVIDOR contestó, diga sí o no (2xx o 4xx): no se insiste. Sin red o con un 5xx, falta su respuesta. */
    private suspend fun confirmar(pedido: Pair<String, String>): Boolean {
        val error = folios.confirmarImpresion(pedido.first, pedido.second).exceptionOrNull()
        val contestada = error == null || error is PedidoYaCambio || (error is BackendHttpException && error.statusCode in 400..499)
        if (!contestada) Timber.w(error, "🧾 [Folios] La comanda de %s salió y su confirmación quedó sin respuesta", pedido.second)
        synchronized(salieronAqui) { salieronAqui[pedido] = contestada }
        return contestada
    }

    companion object {
        /** D661 · Ruling 50: el reclamo dura 90 s en el SERVIDOR; con 15 s de margen, a los 75 s ya no se empieza el papel. */
        const val EDAD_MAXIMA_DEL_RECLAMO_MS = 75_000L
        private const val TOPE_DE_SALIERON = 200

        /** Cada cuánto se mira si el cobro ya soltó el lector. */
        private const val PAUSA_DEL_LECTOR_MS = 500L
    }
}

/**
 * La impresora sólo sabe de renglones de cuenta: sin precios (la cocina no los necesita) y con las extras como modificadores.
 * Un paquete de clases no se prepara: no va (hz:3a184f5b:D7).
 */
private fun ComandaDeFolio.renglonesDeCocina(): List<OrderItem> = renglones.filterNot { it.esPaquete }.mapIndexed { i, r ->
    OrderItem(
        id = "$orderId-$i",
        orderId = orderId,
        productId = "",
        productName = r.nombre,
        productSku = null,
        quantity = r.cantidad,
        unitPrice = BigDecimal.ZERO,
        totalPrice = BigDecimal.ZERO,
        modifiers = r.extras.map {
            ProductModifier(
                id = "",
                name = if (it.cantidad > 1) "${it.cantidad}x ${it.nombre}" else it.nombre,
                priceAdjustment = BigDecimal.ZERO,
                type = ModifierType.MULTIPLE_CHOICE,
            )
        },
        notes = r.nota,
        kitchenStatus = KitchenStatus.PENDING,
        createdAt = Instant.EPOCH,
        sentToKitchenAt = null,
    )
}
