package com.jaac.avoqado_tpv.features.checkout.data

import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.checkout.domain.descuentoParaImprimir
import com.jaac.avoqado_tpv.features.checkout.domain.descuentosParaImprimir
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesParaImprimir
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.referenciaDeEfectivo
import com.jaac.avoqado_tpv.features.payment.domain.repository.EstadoEnCola
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.math.BigDecimal
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * 💵 «Cobrar» sin red: el ticket de una venta guardada, incluida la venta en $0, con el MISMO impresor que
 * la pantalla de éxito de cada sabor — PAX: `PrinterManager.printReceipt`; Nexgo: el ticket de `AngelPayTicketBuilder` por el SDK —, con
 * los datos del negocio de `SecureStorage` y los renglones de la venta guardada (nunca de la red). Sin folio.
 *
 * hz:6e9bf65f:D17: `recibo` es el ticket de esa venta y sólo llega cuando ya quedó registrada: el papel lleva su QR y ya no dice «Venta guardada
 * sin conexión». Sin él (sin internet, en la cola, en revisión, en $0) sale con ese aviso y sin QR (founder, 12-oct: `precedentes.md`, «Comandera en terminal»).
 *
 * El gateway de AngelPay va con [Provider]: inyectarlo directo lo construye al arrancar también en PAX (`NexgoFlavorHiltGraphTest`).
 */
@Singleton
class ImpresoraDeVentaGuardada @Inject constructor(
    private val printerManager: PrinterManager,
    private val ticketBuilder: AngelPayTicketBuilder,
    private val angelPaySdkGateway: Provider<AngelPaySdkGateway>,
    private val secureStorage: SecureStorage,
) {
    companion object {
        /**
         * hz:6e9bf65f:D17: el ticket de esa venta para su papel, leído AL IMPRIMIR: la pantalla puede tardar en enterarse de que ya se registró.
         * null mientras no conste que subió limpia (misma regla que la pantalla de la PAX). Sólo lee la cola de esta terminal, nunca la red.
         * Registrada sin ticket a la mano: liga vacía, el papel no inventa un QR.
         */
        suspend fun reciboSiYaSeRegistro(cola: PaymentQueueRepository, venta: VentaLocal, propinaCents: Int): PaymentReceipt? {
            val fila = cola.observarEstadoDeVenta(referenciaDeEfectivo(venta.llave))
                .catch { Timber.w(it, "🖨️ [VentaGuardada] No se pudo leer la cola; el papel sale como venta guardada") }
                .firstOrNull()
            return fila?.let { reciboDeLaFila(cola, it, venta, propinaCents) }
        }

        /** La misma regla, con la fila ya leída (hz:23711749:D2: la que recibe el vigía de la pantalla). */
        fun reciboDeLaFila(cola: PaymentQueueRepository, fila: EstadoEnCola, venta: VentaLocal, propinaCents: Int): PaymentReceipt? {
            val monto = BigDecimal.valueOf(venta.totalCents.toLong(), 2)
            val propina = BigDecimal.valueOf(propinaCents.toLong(), 2)
            if (!fila.esElEfectivoRegistrado(venta.llave, monto.toPlainString(), propina.toPlainString())) return null
            return (cola.reciboDe(venta.llave) ?: PaymentReceipt("", "", "", monto, propina)).takeIf { it.veredictoDelServidor.esVentaNormal }
        }

        suspend fun imprimirEnPax(
            venta: VentaLocal,
            propinaCents: Int,
            printerManager: PrinterManager,
            secureStorage: SecureStorage,
            recibo: PaymentReceipt? = null,
        ): Result<Unit> = withContext(Dispatchers.IO) {
            val fiscal = secureStorage.datosFiscalesDelTicket(venta.venueId) // D50: los del negocio de la venta
            printerManager.printReceipt(
                receiptUrl = recibo?.receiptUrl,
                amount = BigDecimal.valueOf(venta.totalCents.toLong() + propinaCents, 2).toPlainString(),
                authCode = "EFECTIVO",
                tipAmount = BigDecimal.valueOf(propinaCents.toLong(), 2).toPlainString(),
                cardDetails = CardDetails.CASH,
                referenceNumber = referenciaDeEfectivo(venta.llave),
                venueName = secureStorage.getVenueName(),
                venueLogoUrl = secureStorage.getVenueLogo().takeIf { venta.venueId == secureStorage.getVenueId() }, // hz:23711749:D1: nunca el de otro negocio
                venueLegalName = fiscal.legalName,
                venueRfc = fiscal.rfc,
                venueRegimenFiscal = fiscal.regimenFiscal, // hz:41d22374:D3
                venueAddress = secureStorage.getVenueAddress(),
                venueCity = secureStorage.getVenueCity(),
                venueState = secureStorage.getVenueState(),
                venueZipCode = secureStorage.getVenueZipCode(),
                staffName = secureStorage.getStaffName(),
                orderNumber = null,
                orderItems = renglonesParaImprimir(venta),
                discountAmount = descuentoParaImprimir(venta).toPlainString(),
                descuentos = descuentosParaImprimir(venta),
                autofacturaAvailable = recibo?.autofacturaAvailable == true,
                ventaGuardadaSinConexion = recibo == null,
                textosDelPie = secureStorage.textosDelPie(venta.venueId), // hz:41d22374:D2, como los fiscales
            )
        }
    }

    suspend fun imprimir(venta: VentaLocal, propinaCents: Int = 0, recibo: PaymentReceipt? = null): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val renglones = renglonesParaImprimir(venta)
            val total = BigDecimal.valueOf(venta.totalCents.toLong(), 2)
            val descuento = descuentoParaImprimir(venta)
            val referencia = referenciaDeEfectivo(venta.llave)
            if (BuildConfig.ENABLE_PAX_SDK) {
                imprimirEnPax(venta, propinaCents, printerManager, secureStorage, recibo)
            } else {
                val fiscal = secureStorage.datosFiscalesDelTicket(venta.venueId) // D50: los del negocio de la venta
                val ticket = ticketBuilder.buildPaymentTicket(
                    amount = total,
                    tipAmount = BigDecimal.valueOf(propinaCents.toLong(), 2),
                    authCode = "EFECTIVO",
                    referenceNumber = referencia,
                    venueName = secureStorage.getVenueName(),
                    venueLegalName = fiscal.legalName,
                    venueRfc = fiscal.rfc,
                    venueRegimenFiscal = fiscal.regimenFiscal, // hz:41d22374:D3
                    venueAddress = secureStorage.getVenueAddress(),
                    venueCity = secureStorage.getVenueCity(),
                    venueState = secureStorage.getVenueState(),
                    venueZipCode = secureStorage.getVenueZipCode(),
                    venueTimeZone = TimeZone.getTimeZone(VenueTimeZone.get(secureStorage)),
                    staffName = secureStorage.getStaffName(),
                    orderNumber = null,
                    receiptUrl = recibo?.receiptUrl,
                    autofacturaAvailable = recibo?.autofacturaAvailable == true,
                    appVersionName = BuildConfig.VERSION_NAME,
                    orderItems = renglones,
                    discountAmount = descuento,
                    descuentos = descuentosParaImprimir(venta),
                    isCash = true,
                    ventaGuardadaSinConexion = recibo == null,
                    textosDelPie = secureStorage.textosDelPie(venta.venueId), // hz:41d22374:D2, como los fiscales
                )
                angelPaySdkGateway.get().printTicket(ticket)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.e(e, "🖨️ [VentaGuardada] No se pudo imprimir el ticket de la venta guardada")
            Result.failure(e)
        }
    }
}
