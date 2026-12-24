package com.jaac.avoqado_tpv.core.util

import com.jaac.avoqado_tpv.core.presentation.screens.cobrarPagoRapido
import com.jaac.avoqado_tpv.core.presentation.screens.conComaDeMiles
import com.jaac.avoqado_tpv.core.printer.TotalesDelCobro
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.textoDelValor
import com.jaac.avoqado_tpv.features.ordering.domain.DescuentoDelCliente
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordAngelPayRefundUseCase
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.time.Instant

/** hz:d5513640:D4 (23-dic): «Cobrar», Pago rápido, Pagos y el ticket decían «$1250.00». En pantalla y en papel va «$1,250.00». */
class ComaDeMilesTest {

    @Test fun `el carrito de Cobrar lleva coma de miles`() {
        val carrito = CartState(items = listOf(CartItem(type = CartItemType.CustomAmount, name = "Importe", unitPriceCents = 125_000)))
        assertEquals("$1,250.00", carrito.totalDisplay)
        assertEquals("$1,250.00", carrito.subtotalDisplay)
    }

    @Test fun `Pago rapido pone la coma mientras se teclea y no inventa decimales`() {
        val visto = listOf("0", "125", "1250", "1250.", "1250.5", "1234567.89", "0.05").map(::conComaDeMiles)
        assertEquals(listOf("0", "125", "1,250", "1,250.", "1,250.5", "1,234,567.89", "0.05"), visto)
    }

    /** Lo que se manda a cobrar viaja sin coma: con ella `toBigDecimalOrNull` da null. */
    @Test fun `lo que Pago rapido manda a cobrar no lleva coma`() {
        assertEquals("1250.00" to "0", cobrarPagoRapido("1250"))
    }

    @Test fun `Pagos lleva coma, tambien en un reembolso`() {
        fun pago(monto: String, propina: String = "0") = Payment(
            id = "p1", orderId = null, orderNumber = null, venueId = "v1", amount = BigDecimal(monto), tipAmount = BigDecimal(propina),
            totalAmount = BigDecimal(monto) + BigDecimal(propina), method = PaymentMethod.CARD, processedBy = null,
            createdAt = Instant.EPOCH, status = PaymentStatus.COMPLETED, tableName = null,
        )
        val p = pago("12500", "1250.5")
        assertEquals(listOf("$12,500.00", "$1,250.50", "$13,750.50"), listOf(p.formatAmount(), p.formatTipAmount(), p.formatTotalAmount()))
        assertEquals("$-1,250.00", pago("-1250").formatTotalAmount())
    }

    @Test fun `el papel de la PAX y el de la Nexgo llevan coma y el importe cabe en el renglon`() {
        val pax = TotalesDelCobro.renglonesPax(
            TotalesDelCobro.desdeLoCobrado(BigDecimal("13750.00"), BigDecimal("1250.00"), BigDecimal.ZERO, emptyList()), emptyList(),
        )
        assertTrue(pax.toString(), pax.any { it.endsWith("$12,500.00 MXN") } && pax.any { it.endsWith("$1,250.00 MXN") })
        assertTrue(pax.toString(), pax.all { it.length <= 32 })

        val nexgo = AngelPayTicketBuilder().buildPaymentTicket(
            amount = BigDecimal("12500.00"), tipAmount = BigDecimal("1250.00"), authCode = "A1", referenceNumber = "1",
            venueName = "Estética Luna", staffName = "Ana", orderNumber = "42", isCash = false,
        )
        val importes = (nexgo.header + nexgo.body + nexgo.footer).mapNotNull { it.right }
        assertTrue(importes.toString(), importes.containsAll(listOf("$12,500.00 MXN", "$1,250.00 MXN", "$13,750.00 MXN")))
    }

    /** Auditoría r1: en «RESUMEN DE PAGOS» cada pago llevaba coma y los totales no; un extra o un pago grande pasaba de 32 columnas. */
    @Test fun `el resumen de Pagos y los extras llevan coma y caben en el renglon`() {
        assertEquals("Tarjeta (3):          $12,500.00", TotalesDelCobro.totalDelResumen("Tarjeta", 3, BigDecimal("12500")))
        assertEquals("TOTAL (120 pagos): $1,234,567.89", TotalesDelCobro.totalDelResumen("TOTAL", 120, BigDecimal("1234567.89"), " pagos"))
        assertEquals("  + Banquete completo $12,500.00", TotalesDelCobro.renglonDelExtra("Banquete completo para todos", "$12,500.00"))
        assertEquals("  + Tocino                $20.00", TotalesDelCobro.renglonDelExtra("Tocino", "$20.00"))
    }

    @Test fun `el descuento de un cliente se lee con coma`() {
        assertEquals("$1,500.00", textoDelValor(DescuentoDelCliente("d1", "Fijo", DiscountType.FIXED, 1500.0, null)))
    }

    /** Auditoría r1, H5: textos sueltos del cobro que el PR #265 no traía. */
    @Test fun `el candado del segundo reembolso dice el importe con coma`() {
        val fila = mockk<QueuedRefund> { every { amount } returns BigDecimal("1250"); every { permanent } returns false }
        val texto = RecordAngelPayRefundUseCase.mensajeDelCandado(fila)
        assertTrue(texto, "un reembolso de $1,250.00 hecho" in texto)
    }

    @Test fun `la propina tecleada, la verificacion, la recuperacion y la venta serializada pintan el importe con coma`() {
        val raiz = File("src/main/java/com/jaac/avoqado_tpv")
        val sinComa = listOf(
            "core/presentation/components/TipInputBottomSheet.kt", "features/verification/presentation/VerificationScreen.kt",
            "features/payment/presentation/BlumonRecoveryContent.kt", "features/serialized_sale/presentation/SerializedSaleScreen.kt",
        ).flatMap { ruta ->
            File(raiz, ruta).readLines().filter { l -> Regex("""\$\$(amount|displayAmount|price)"|\$\$\{(BigDecimal|uiState\.enteredPrice|scanResult\.suggestedPrice)""").containsMatchIn(l) }.map { "$ruta: ${it.trim()}" }
        }
        assertEquals(emptyList<String>(), sinComa)
    }

    /** Un importe nuevo con «$» y sin coma de miles en estas pantallas. El kiosco es legacy. */
    @Test fun `ningun importe de Cobrar, Pagos ni el ticket se pinta sin coma`() {
        val raiz = File("src/main/java/com/jaac/avoqado_tpv")
        val sinComa = listOf(
            "core/printer", "features/checkout", "features/ordering/domain", "features/payments", "features/payment/presentation/transactions",
            "features/payment/data/processor/angelpay/AngelPayTicketBuilder.kt",
        )
            .flatMap { File(raiz, it).also { f -> assertTrue("no existe $f", f.exists()) }.walkTopDown().filter { f -> f.extension == "kt" } }
            .flatMap { f ->
                f.readLines().filter { l ->
                    ("$" in l.substringBefore("%.2f") && "%.2f" in l && "trimEnd" !in l) || ("$" in l && "setScale(2" in l && "%," !in l)
                }.map { "${f.name}: ${it.trim()}" }
            }
        assertEquals(emptyList<String>(), sinComa)
    }

    /** hz:52f9dbb7:D1: Caja decía «$2240.5». Un «$» pegado a un número crudo sale sin coma ni centavos. */
    @Test fun `ningun importe de Caja ni de sus papeles se pinta sin coma`() {
        val raiz = File("src/main/java/com/jaac/avoqado_tpv")
        val sinComa = listOf("features/shift/presentation", "core/presentation/components/ShiftStatusBanner.kt", "core/printer/PrinterManager.kt")
            .flatMap { File(raiz, it).also { f -> assertTrue("no existe $f", f.exists()) }.walkTopDown().filter { f -> f.extension == "kt" } }
            .flatMap { f -> f.readLines().filter { "$$" in it }.map { "${f.name}: ${it.trim()}" } }
        assertEquals(emptyList<String>(), sinComa)
    }

    @Test fun `un importe guardado como texto lleva coma y centavos, y lo que no es numero no truena`() {
        assertEquals(listOf("$2,240.50", "$1,994.00", "\$abc"), listOf("2240.5", "1994", "abc").map { CurrencyFormatter.format(it) })
    }

    @Test fun `el renglon de propina del mesero cabe en el papel y deja dos espacios`() {
        val largo = com.jaac.avoqado_tpv.core.printer.ReportPaymentBlock.renglonDePropina("María González", "$12,500.00", 1250)
        assertEquals("María Gonzále:  $12,500.00 (1250)".takeLast(17), largo.takeLast(17))
        assertTrue(largo, largo.length == 32 && "  $12,500.00" in largo)
    }

    @Test fun `el historial y la grafica de pagos de Reportes llevan coma y centavos`() {
        val periodo = com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalPeriod(
            periodStart = Instant.EPOCH, periodEnd = Instant.EPOCH,
            grouping = com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalGrouping.DAILY, label = "Hoy", subtitle = "",
            totalSales = BigDecimal("12450.5"), totalOrders = 1, totalProducts = 1, averageOrderValue = BigDecimal("1250"),
            salesChange = null, ordersChange = null,
        )
        val rebanada = com.jaac.avoqado_tpv.features.reports.domain.models.PaymentMethodBreakdown.PaymentMethodEntry(
            com.jaac.avoqado_tpv.features.reports.domain.models.PaymentMethodBreakdown.PaymentMethod.CASH, BigDecimal("12450"), BigDecimal("100"), "Efectivo",
        )
        assertEquals(listOf("$12,450.50", "$1,250.00", "$12,450.00"), listOf(periodo.formatTotalSales(), periodo.formatAverageOrderValue(), rebanada.formatAmount()))
    }
}
