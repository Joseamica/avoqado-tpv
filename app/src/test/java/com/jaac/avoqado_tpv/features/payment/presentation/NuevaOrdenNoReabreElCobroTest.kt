package com.jaac.avoqado_tpv.features.payment.presentation

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * 🧾 hz:nube0000:nac244bc (25-nov). En la PAX, todos los botones del recibo («Nueva Orden», «Nuevo Pago», «Listo», liberar la mesa…)
 * hacen `resetPayment()` y luego salen a otra pantalla; dos de ellos («Nueva Orden» de Mesas y liberar la mesa) esperan antes a la red.
 * Mientras tanto la pantalla está en `Idle`, y el arranque automático de `Idle` volvía a abrir el cobro de la cuenta YA pagada con sus
 * mismos argumentos (calificación, propina, métodos de pago). Ahora, si esta pantalla ya cobró, `Idle` sólo espera la salida.
 * El kiosco no cambia: su pantalla arranca el siguiente cobro con el mismo ViewModel.
 *
 * La pantalla no se puede ejecutar aquí (`createComposeRule` sólo está en `androidTest`): se lee la fuente, como en
 * `PagoRapidoConservaElMontoTest`. La Nexgo no lo necesita: su arranque automático vive fuera de los estados y no se repite al
 * volver a `Idle` (`AngelPayPaymentScreen`).
 */
class NuevaOrdenNoReabreElCobroTest {
    private val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()

    private fun ramaIdle(): String {
        val inicio = pantalla.indexOf("is PaymentState.Idle -> {")
        require(inicio >= 0) { "No encontré la rama Idle de PaymentScreen" }
        return pantalla.substring(inicio, pantalla.indexOf("is PaymentState.ConfiguringKernel ->", inicio))
    }

    @Test
    fun `la marca de cobro hecho excluye al kiosco`() {
        assertThat(pantalla).contains("val huboCobroEnEstaPantalla = propinaDeMesaCobrada && !isKioskPayment")
    }

    @Test
    fun `tras un cobro hecho Idle no vuelve a arrancar el cobro y sólo espera la salida`() {
        val idle = ramaIdle()
        val arranque = idle.indexOf("LaunchedEffect(")
        val guarda = idle.indexOf("if (huboCobroEnEstaPantalla) return@LaunchedEffect")
        val primeraAccion = idle.indexOf("viewModel.setFolio(folio)")
        assertThat(arranque).isAtLeast(0)
        assertThat(guarda).isGreaterThan(arranque)
        assertThat(guarda).isLessThan(primeraAccion)
        assertThat(idle).contains("if (huboCobroEnEstaPantalla || initialAmount != null || isRefundMode)")
        assertThat(idle).contains("huboCobroEnEstaPantalla -> \"Un momento...\"")
    }

    /** hz:15ec4b14:D7, Codex r4 #1: «Reintentar» regresa a `Idle` y abría el lector sin preguntar si ese cobro ya tuvo otro reembolso. */
    @Test
    fun `P1 el reembolso arranca en un solo lugar, y antes pregunta si ese cobro ya tuvo otro`() {
        assertThat(pantalla.split("viewModel.startRefund(")).hasSize(2)
        val idle = ramaIdle()
        val pregunta = idle.indexOf("antesDeReembolsar()?.let")
        val salida = idle.indexOf("return@LaunchedEffect", pregunta)
        assertThat(pregunta).isAtLeast(0)
        assertThat(salida).isGreaterThan(pregunta)
        assertThat(salida).isLessThan(idle.indexOf("viewModel.startRefund("))
        assertThat(idle).contains("PaymentErrorContent(message = motivo, canRetry = false") // el motivo se lee entero, no en un Toast
        val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()
        assertThat(navegacion.substringAfter("antesDeReembolsar = {").substringBefore("},")).contains("otroReembolsoDelCobro(")
    }

    /**
     * 🪑 hz:1450a1e9:D4: en la Nexgo el arranque automático vive fuera de los estados, pero si la pantalla se vuelve a montar (el POS
     * abrió una devolución encima mientras se liberaba la mesa y luego «atrás») corría otra vez y ofrecía la cuenta pagada. Con un cobro
     * hecho (también el recibo en cola) ya no arranca.
     */
    @Test
    fun `en la Nexgo el arranque automatico no corre tras un cobro hecho`() {
        val nexgo = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/angelpay/AngelPayPaymentScreen.kt").readText()
        assertThat(nexgo).contains("if (state is AngelPayPaymentState.Success || state is AngelPayPaymentState.Queued) propinaDeMesaCobrada = true")
        assertThat(nexgo).contains("if (initialAmount != null && state is AngelPayPaymentState.Idle && !propinaDeMesaCobrada) {")
    }

    /**
     * 🪑 hz:1450a1e9:D6: en la Nexgo, «Nueva Orden» hace `resetPayment()` mientras Mesas libera la mesa. El estado pasa a `Idle` pero
     * `showSuccessContent` sigue prendido, y la rama del éxito no tenía nada que pintar: se veía la pantalla vacía hasta que llegaba la
     * respuesta del SERVIDOR (la nube lo vio con la liberación retenida). Ahora, con un cobro hecho, `Idle` dice «Un momento...» como la
     * PAX, y esa rama va antes que las del éxito.
     */
    @Test
    fun `en la Nexgo tras un cobro hecho Idle dice Un momento antes que la rama del exito`() {
        val nexgo = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/angelpay/AngelPayPaymentScreen.kt").readText()
        val overlays = nexgo.indexOf("// ── Full-screen overlays (no scaffold)")
        val espera = nexgo.indexOf("propinaDeMesaCobrada && state is AngelPayPaymentState.Idle -> {", overlays)
        val letrero = nexgo.indexOf("AvoqadoLoadingOverlay(message = \"Un momento...\")", espera)
        val exito = nexgo.indexOf("showSuccessContent -> {", overlays)
        assertThat(overlays).isAtLeast(0)
        assertThat(espera).isGreaterThan(overlays)
        assertThat(letrero).isGreaterThan(espera)
        assertThat(letrero).isLessThan(exito)
        assertThat(nexgo.substring(letrero, exito)).contains("return")
    }
}
