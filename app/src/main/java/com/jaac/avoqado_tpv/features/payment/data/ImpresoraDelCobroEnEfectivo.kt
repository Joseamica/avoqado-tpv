package com.jaac.avoqado_tpv.features.payment.data

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import javax.inject.Inject

/** Lo que el papel necesita de un cobro en efectivo de una mesa, sin tipos de otra función (Mesas no conoce los de «Ordenar»). */
data class TicketDeEfectivo(
    /** Lo que se recibió: con propina. */
    val total: BigDecimal,
    val propina: BigDecimal = BigDecimal.ZERO,
    val folio: String? = null,
    /** La liga del ticket digital, para el QR. */
    val url: String? = null,
    val autofactura: Boolean = false,
    /** El cobro quedó guardado aquí y sube después: el papel lo dice. */
    val sinConexion: Boolean = false,
    val renglones: List<Renglon> = emptyList(),
    val descuentos: List<DescuentoConNombre> = emptyList(),
    val cargo: BigDecimal = BigDecimal.ZERO,
) {
    data class Renglon(
        val cantidad: Int,
        val nombre: String,
        val importe: BigDecimal,
        val extras: List<Extra> = emptyList(),
        val nota: String? = null,
        val cortesia: Boolean = false,
        /** Lo que se vendió por peso (hz:2d85d6fc:D1); null en lo demás. */
        val kilos: Double? = null,
        val precioPorKilo: BigDecimal = BigDecimal.ZERO,
    )

    data class Extra(val nombre: String, val precio: BigDecimal)
}

/**
 * hz:9a3fa1e1:D4 (22-dic): el ticket en papel de un cobro en EFECTIVO de Mesas. Antes sólo lo imprimía la tarjeta, y «Compartir» abría el
 * Bluetooth de la terminal. Un solo camino para las dos: [PrinterManager] le dicta a la impresora de la PAX o a la de la Nexgo.
 */
class ImpresoraDelCobroEnEfectivo @Inject constructor(
    private val printerManager: PrinterManager,
    private val secureStorage: SecureStorage,
) {
    /** La N62 no trae impresora: ahí no se ofrece imprimir. */
    suspend fun hayImpresora(): Boolean = withContext(Dispatchers.IO) { printerManager.isPrinterAvailable() }

    /** Bloquea el hilo mientras sale el papel: siempre en IO. */
    suspend fun imprimir(ticket: TicketDeEfectivo): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val venueId = secureStorage.getVenueId()
            val fiscal = secureStorage.datosFiscalesDelTicket(venueId)
            printerManager.printReceipt(
                receiptUrl = ticket.url,
                amount = ticket.total.toPlainString(),
                authCode = "EFECTIVO",
                tipAmount = ticket.propina.toPlainString(),
                cardDetails = CardDetails.CASH,
                venueName = secureStorage.getVenueName(),
                venueLogoUrl = secureStorage.getVenueLogo(),
                venueLegalName = fiscal.legalName,
                venueRfc = fiscal.rfc,
                venueRegimenFiscal = fiscal.regimenFiscal,
                venueAddress = secureStorage.getVenueAddress(),
                venueCity = secureStorage.getVenueCity(),
                venueState = secureStorage.getVenueState(),
                venueZipCode = secureStorage.getVenueZipCode(),
                staffName = secureStorage.getStaffName(),
                orderNumber = ticket.folio,
                orderItems = ticket.renglones.mapIndexed(::renglonDelPapel),
                discountAmount = ticket.descuentos.fold(BigDecimal.ZERO) { suma, d -> suma + d.monto }.toPlainString(),
                autofacturaAvailable = ticket.autofactura,
                serviceChargeAmount = ticket.cargo.toPlainString(),
                ventaGuardadaSinConexion = ticket.sinConexion,
                textosDelPie = secureStorage.textosDelPie(venueId),
                descuentos = ticket.descuentos,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "🖨️ [Mesas] No se pudo imprimir el ticket del efectivo")
            Result.failure(e)
        }
    }

    private fun renglonDelPapel(i: Int, r: TicketDeEfectivo.Renglon) = OrderItem(
        id = "renglon-$i",
        orderId = "",
        productId = "",
        productName = r.nombre,
        productSku = null,
        quantity = r.cantidad,
        unitPrice = if (r.kilos != null) r.precioPorKilo else r.importe.divide(BigDecimal(r.cantidad.coerceAtLeast(1)), 2, RoundingMode.HALF_UP),
        totalPrice = r.importe,
        modifiers = r.extras.mapIndexed { n, e ->
            ProductModifier(id = "extra-$n", name = e.nombre, priceAdjustment = e.precio, type = ModifierType.MULTIPLE_CHOICE)
        },
        notes = r.nota,
        isCortesia = r.cortesia,
        kitchenStatus = KitchenStatus.PENDING,
        createdAt = Instant.now(),
        sentToKitchenAt = null,
        weightQuantity = r.kilos,
    )
}
