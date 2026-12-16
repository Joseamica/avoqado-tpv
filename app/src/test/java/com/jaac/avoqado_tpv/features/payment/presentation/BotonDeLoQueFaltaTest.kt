package com.jaac.avoqado_tpv.features.payment.presentation

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import java.math.BigDecimal

/**
 * D34 (Codex r1 #2): sin «Órdenes», «Continuar pagando» de un abono que mandó el POS ya no abre la cuenta en la terminal (el
 * pedido es del POS: abrirlo aquí invitaba a cobrarlo otra vez). El botón lo dice y regresa a donde estaba la terminal.
 */
class BotonDeLoQueFaltaTest {

    @Test
    fun `un cobro de la terminal que deja saldo sigue diciendo Continuar pagando`() {
        assertThat(textoDelBotonDeLoQueFalta(BigDecimal("50"), restoLoCobraElPos = false)).isEqualTo("Continuar pagando \$50.00")
    }

    @Test
    fun `P1 un abono que mando el POS dice que lo que falta se cobra en el POS`() {
        assertThat(textoDelBotonDeLoQueFalta(BigDecimal("50.5"), restoLoCobraElPos = true)).isEqualTo("Listo · faltan \$50.50 en el POS")
    }

    /** hz:59bd10f3:D2 (Codex r2): el SERVIDOR no dijo cuánto falta. Sin inventar la cantidad, la terminal regresa a donde estaba. */
    @Test
    fun `D2 un cobro del POS sin saber cuanto falta dice Listo y regresa a donde estaba`() {
        assertThat(textoDelBotonDeLoQueFalta(null, restoLoCobraElPos = true)).isEqualTo("Listo")
        assertThat(elReciboVuelveALaCuenta(null, restoLoCobraElPos = true, hayCuenta = true)).isTrue()
    }

    /** Codex r3: con la tarjeta aprobada y el registro en cola, el éxito no trae la cuenta: la pone la pantalla. */
    @Test
    fun `D2 con el cobro del POS en cola tambien dice Listo`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        val llamada = pantalla.substringAfter("                            PaymentSuccessContent(\n").substringBefore("onPrintReceipt")
        assertThat(llamada).contains("orderId = currentState.orderId ?: orderId,")
    }

    @Test
    fun `D2 lo demas no cambia de boton`() {
        // Pagado completo, cobro de la terminal sin saldo conocido y pago rápido del POS (sin cuenta): «Nueva venta» o «Nuevo Pago».
        assertThat(elReciboVuelveALaCuenta(BigDecimal("0.00"), restoLoCobraElPos = true, hayCuenta = true)).isFalse()
        assertThat(elReciboVuelveALaCuenta(null, restoLoCobraElPos = false, hayCuenta = true)).isFalse()
        assertThat(elReciboVuelveALaCuenta(null, restoLoCobraElPos = true, hayCuenta = false)).isFalse()
        assertThat(elReciboVuelveALaCuenta(BigDecimal("50"), restoLoCobraElPos = false, hayCuenta = true)).isTrue()
    }

    @Test
    fun `P1 el boton de un abono del POS regresa a donde estaba la terminal, no a la cuenta`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        val bloque = pantalla.substringAfter("onContinuePayment = {").substringBefore("restoLoCobraElPos = ")
        val delPos = bloque.indexOf("CobroRemotoDelPos.esCobroDelPos(paymentSource)")
        assertThat(delPos).isAtLeast(0)
        // La rama del POS (antes del `else`) regresa con onNavigateBack y no abre la orden.
        val ramaDelPos = bloque.substring(delPos).substringBefore("} else {")
        assertThat(ramaDelPos).contains("onNavigateBack()")
        assertThat(ramaDelPos).doesNotContain("onNavigateToOrder(")
    }
}
