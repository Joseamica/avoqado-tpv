package com.jaac.avoqado_tpv.features.payment.domain

import com.jaac.avoqado_tpv.features.payment.presentation.sinEmpezarOtroCobro
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bloque 3d (D8, D10): qué dicen la espera y los botones de una venta a meses que no pasó. */
class BotonesDeMesesTest {

    private fun error(
        meses: Int?, no: NoDeMeses? = null, canRetry: Boolean = true, efectivo: Boolean = false, reintento: ReintentoDeEfectivo? = null,
    ) = PaymentState.Error(
        message = "x", canRetry = canRetry, showCashFallback = efectivo, noDeMeses = no,
        context = RetryContext(
            amount = "900.00", tipAmount = "0.00", rating = null, merchantAccountId = "m1", selectedMsiMonths = meses, reintentoDeEfectivo = reintento,
        ),
    )

    @Test fun `cada boton dice lo que va a cobrar`() {
        val tabla = listOf(
            error(3, NoDeMeses.LA_TARJETA) to BotonesDeMeses("Usar otra tarjeta a 3 meses", deContado = true),
            error(3, NoDeMeses.EL_CHIP) to BotonesDeMeses("Usar otra tarjeta a 3 meses", deContado = true),
            error(3, NoDeMeses.EL_PLAZO) to BotonesDeMeses(null, deContado = true), // otra tarjeta tampoco pasaría
            error(3) to BotonesDeMeses("Reintentar a 3 meses", deContado = true),
            error(null) to BotonesDeMeses("Reintentar", deContado = false),
            PaymentState.Error("x", context = null) to BotonesDeMeses("Reintentar", deContado = false),
        )
        for ((error, esperado) in tabla) assertEquals("$error", esperado, botonesDeMeses(error))
    }

    @Test fun `con el cobro en duda no hay ninguno, ni a meses ni de contado`() {
        for (meses in listOf(3, null)) assertEquals(BotonesDeMeses(null, deContado = false), botonesDeMeses(error(meses, canRetry = false)))
    }

    /** hz:77a30fe8:D2: sin poder empezar otro cobro tampoco sale «Cobrar de contado», que es otro cobro. */
    @Test fun `con la sucursal suspendida no ofrece cobrar, ni a meses ni de contado`() {
        for (no in listOf(null) + NoDeMeses.entries) {
            val error = sinEmpezarOtroCobro(error(3, no), "La sucursal está suspendida")
            assertEquals("$no", BotonesDeMeses(null, deContado = false), botonesDeMeses(error))
        }
    }

    /** Sin red sale «Cobrar en Efectivo»: de contado con tarjeta fallaría igual. */
    @Test fun `sin red no ofrece cobrar de contado con tarjeta`() {
        assertEquals(BotonesDeMeses("Reintentar a 3 meses", deContado = false), botonesDeMeses(error(3, efectivo = true)))
    }

    /** El dinero ya está en el cajón: ahí «Reintentar» es volver a registrarlo, aunque la sesión recuerde los meses del «no» de antes. */
    @Test fun `un efectivo que no se pudo registrar no se ofrece a meses ni de contado`() {
        for (reintento in ReintentoDeEfectivo.entries) {
            assertEquals(BotonesDeMeses("Reintentar", deContado = false), botonesDeMeses(error(3, reintento = reintento)))
        }
    }

    @Test fun `los textos`() {
        assertEquals("3 meses sin intereses", textoDelPlazo(3, hayMeses = true))
        assertEquals("Pago de contado", textoDelPlazo(null, hayMeses = true))
        assertEquals(null, textoDelPlazo(null, hayMeses = false))
        assertEquals("Esta tarjeta no acepta meses sin intereses", textoDelNo(NoDeMeses.LA_TARJETA, 12))
        assertEquals("Esta terminal no puede cobrar a meses con esta tarjeta; de contado, acércala", textoDelNo(NoDeMeses.EL_CHIP, 12))
        assertEquals("Los 12 meses sin intereses no están disponibles", textoDelNo(NoDeMeses.EL_PLAZO, 12))
        val ventana = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/MerchantSelectionContent.kt").readText()
        assertTrue("la ventana que lo pregunta usa las palabras de la espera", "label = DE_CONTADO," in ventana)
    }

    /** La pantalla es privada y aquí no hay Compose: su cableado se lee de la fuente, como `PantallaPasaReiniciarTest`. */
    @Test fun `PaymentScreen usa estos botones y ensena el plazo en la espera, al autorizar y en Cobrado`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        fun veces(texto: String) = pantalla.split(texto).size - 1
        for ((linea, cuantas) in listOf(
            "enableMsiPromotions = viewModel.ofreceMeses," to 1,
            "conMeses = viewModel.ofreceMeses && visibleMerchants.any { it.availableMsiMonths.isNotEmpty() }," to 1,
            "val botones = botonesDeMeses(ofrece)" to 1,
            "canRetry = botones.reintentar != null," to 1,
            "retryText = botones.reintentar.orEmpty()," to 1,
            "currentState.context?.copy(selectedMsiMonths = null)?.takeIf { botones.deContado && !isRefundMode }" to 1,
            "plazo = currentState.plazo," to 3, // la espera, «Procesando chip...» y «Autorizando con el banco...»
            "soloChip = currentState.soloChip," to 1,
            "plazo = currentState.cardDetails?.meses?.let(::textoDeMeses)," to 1,
        )) assertEquals(linea, cuantas, veces(linea))
        // De una línea, para leer bloques enteros: lo que cobra «Cobrar de contado» y que el plazo de verdad se pinte.
        val corrido = pantalla.replace(Regex("\\s+"), " ")
        for (bloque in listOf(
            "onDeContado = deContado?.let { contexto -> { puerta.abrir(sinConfirmar = { viewModel.returnToSelectingMerchantFromError(contexto) }) { " +
                "viewModel.retryPayment(contexto) } } },",
            "plazo?.let { PlazoDelCobro(it) } // Instructions", // la espera
            "plazo?.let { Spacer(modifier = Modifier.height(10.dp)) PlazoDelCobro(it) }", // «Procesando chip...» y «Autorizando con el banco...»
            "plazo?.let { Text( text = it,", // «Cobrado»
        )) assertEquals(bloque, 2, corrido.split(bloque).size)
        val errores = pantalla.substringAfter("private fun PaymentErrorContent(").substringBefore("\n}\n")
        val enOrden = listOf("BotonReiniciar(", "\"Cobrar en Efectivo\"", "text = retryText", "\"Cobrar de contado\"", "text = cancelText")
        assertTrue(enOrden.all { it in errores })
        assertEquals(enOrden, enOrden.sortedBy { errores.indexOf(it) })
    }
}
