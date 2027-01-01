package com.jaac.avoqado_tpv.features.payment.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 🔴 D13 (encargo ff3278): el banco aprobó y la libreta no pudo escribirlo. La pantalla de la PAX ya no dice «Aprobado» a secas.
 *
 * Es de FUENTE, como [CobroSinSesionNoSeDescartaTest]: las pruebas de comportamiento sólo ejercitan la variante SANDBOX y la de
 * PRODUCCIÓN es la que mueve dinero real. Esto lee las dos.
 */
class AprobacionSinGuardarFuenteTest {

    private val variantes = listOf(
        "sandbox" to File("src/sandbox/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt"),
        "production" to File("src/production/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt"),
    )

    private fun fuente(archivo: File): String = archivo.readText()

    private fun entre(fuente: String, desde: String, hasta: String, nombre: String): String {
        val inicio = fuente.indexOf(desde)
        assertTrue("[$nombre] no se encontró «$desde»", inicio >= 0)
        val fin = fuente.indexOf(hasta, inicio + desde.length)
        assertTrue("[$nombre] no se encontró «$hasta» después de «$desde»", fin > inicio)
        return fuente.substring(inicio, fin)
    }

    @Test
    fun `P1 tras AUTORIZADO la pantalla pregunta si la aprobacion quedo guardada y si no, avisa en ambar`() {
        for ((nombre, archivo) in variantes) {
            val funcion = entre(archivo.readText(), "private fun handlePaymentSuccess(", "private fun extractCardDetailsFromBlumonResponse(", nombre)
            val tramo = entre(funcion, "// 📒 [Libreta] Money moved", "recordPaymentUseCase(", nombre)
            val autorizado = tramo.indexOf("paymentAttemptLedger.markAuthorized(")
            val pregunta = tramo.indexOf("paymentAttemptLedger.aprobacionPendienteDeGuardar(")
            assertTrue("[$nombre] no pregunta a la libreta si la aprobación quedó guardada", pregunta >= 0)
            assertTrue("[$nombre] pregunta ANTES de AUTORIZADO (que también la sella)", autorizado in 0 until pregunta)
            assertTrue("[$nombre] no avisa en ámbar", tramo.contains("buildApprovalNotSavedState("))
        }
    }

    @Test
    fun `P1 sin sesion y sin la aprobacion guardada no dice que quedo guardada en el equipo`() {
        for ((nombre, archivo) in variantes) {
            val funcion = entre(archivo.readText(), "private fun handlePaymentSuccess(", "private fun extractCardDetailsFromBlumonResponse(", nombre)
            val rama = entre(funcion, "if (!hasAuth || !hasStaffId || !hasVenueId) {", "return@launch", nombre)
            assertTrue("[$nombre] la rama sin sesión no mira si la aprobación quedó guardada",
                rama.contains("paymentAttemptLedger::aprobacionPendienteDeGuardar") && rama.contains("buildRecordingLostState("))
        }
    }

    @Test
    fun `P2 el aviso es el mismo en las dos variantes`() {
        val textos = variantes.map { (nombre, archivo) ->
            entre(archivo.readText(), "internal fun buildApprovalNotSavedState(", "    }\n", nombre)
        }
        assertEquals("production y sandbox divergen en el aviso de D13", textos[0], textos[1])
    }

    /** hz:6e9bf65f:D8: el comportamiento lo prueba `SinFilaDeLaAppTest`, que sólo corre SANDBOX. */
    @Test
    fun `el Ticket pendiente del motor se completa igual en las dos variantes`() {
        val textos = variantes.map { (nombre, archivo) ->
            val fuente = archivo.readText()
            val funcion = entre(fuente, "private fun handlePaymentSuccess(", "private fun extractCardDetailsFromBlumonResponse(", nombre)
            entre(funcion, "if (aprobadoDelMotor != null) {", "if (!hasAuth || !hasStaffId || !hasVenueId) {", nombre) to
                entre(fuente, "private var esperaDelReciboDelMotor", "private fun exitoConAvisoDeLaLibreta(", nombre)
        }
        assertTrue("la rama del motor no espera el recibo", textos[0].first.contains("esperarElReciboDelMotor("))
        assertEquals("production y sandbox divergen en el Ticket pendiente del motor", textos[0], textos[1])
    }

    @Test
    fun `P1 Codex r2-3 el primer Aprobado ya sale con el aviso - chip y contactless`() {
        for ((nombre, archivo) in variantes) {
            // Ronda 1, A (SDK propio): el éxito de hoy vive en UNA función, `pintarCobroAprobado`, que llaman el chip, el sin contacto
            // y el motor. La publicación con la libreta aparece una sola vez, dentro de esa función.
            val veces = archivo.readText().split("_state.value = exitoConAvisoDeLaLibreta(PaymentState.Success(").size - 1
            assertEquals("[$nombre] el éxito se publica fuera de pintarCobroAprobado o sin la libreta", 1, veces)
            val exito = entre(fuente(archivo), "private fun pintarCobroAprobado(", "\n    }\n", nombre)
            assertTrue("[$nombre] pintarCobroAprobado no publica el éxito con la libreta",
                exito.contains("_state.value = exitoConAvisoDeLaLibreta(PaymentState.Success("))
            assertEquals("[$nombre] el chip, el sin contacto y el motor no pasan todos por pintarCobroAprobado", 4,
                archivo.readText().split("pintarCobroAprobado(").size - 1)
            // Codex r3 #4: que la función de verdad pregunte a la libreta y ponga el aviso (no sólo que se llame).
            val cuerpo = entre(fuente(archivo), "private fun exitoConAvisoDeLaLibreta(", "\n\n", nombre)
            assertTrue("[$nombre] exitoConAvisoDeLaLibreta no pregunta a la libreta",
                cuerpo.contains("paymentAttemptLedger::aprobacionPendienteDeGuardar"))
            assertTrue("[$nombre] exitoConAvisoDeLaLibreta no pone el aviso", cuerpo.contains("buildApprovalNotSavedState(exito"))
            // Y el vigilante quita el aviso si la aprobación se guarda mientras se registra (Codex r3 #2).
            val tramo = entre(fuente(archivo), "// 📒 [Libreta] Money moved", "recordPaymentUseCase(", nombre)
            assertTrue("[$nombre] sin vigilante del aviso", tramo.contains("vigilarAprobacionSinGuardar(attemptIdForLedger)"))
            val vigilante = entre(fuente(archivo), "private fun vigilarAprobacionSinGuardar(", "\n    }\n", nombre)
            assertTrue("[$nombre] el vigilante no lee la fila (un veredicto del servidor no la soltaría)",
                vigilante.contains("paymentAttemptLedger.revisarAprobacionPendiente(attemptId)"))
            assertTrue("[$nombre] el vigilante no limpia también «No se pudo imprimir» (Codex r6 #3)",
                vigilante.contains("quitarAvisoDeAprobacionSinGuardar(_state.value)"))
            val quitar = entre(fuente(archivo), "private fun quitarAvisoDeAprobacionSinGuardar(", "\n    }\n", nombre)
            assertTrue("[$nombre] quitar el aviso no cubre la pantalla de impresión", quitar.contains("is PaymentState.PrintError ->"))
            assertTrue("[$nombre] AUTORIZADO no limpia el aviso", tramo.contains("quitarAvisoDeAprobacionSinGuardar(_state.value)"))
        }
    }

    @Test
    fun `P2 Codex r2-4 la prueba de venta no confunde el aviso de D13 con una venta en cola`() {
        // Encargo 1df453: el texto salió de la pantalla a `mensajeDePruebaDeVenta`; se prueba su comportamiento.
        val d13 = com.jaac.avoqado_tpv.features.payment.domain.PaymentState.Success(
            authCode = "A1", amount = "85.00", pendingSyncMessage = "no se pudo guardar", aprobacionSinGuardar = true,
        )
        assertEquals("la pantalla manda a «Pendientes» con el aviso de D13", null,
            com.jaac.avoqado_tpv.features.verification.presentation.mensajeDePruebaDeVenta(true, d13) { null })
    }

    @Test
    fun `P2 al cerrar No se pudo imprimir no revive el aviso si la aprobacion ya quedo a salvo`() {
        for ((nombre, archivo) in variantes) {
            val cuerpo = entre(fuente(archivo), "fun dismissPrintError() {", "\n    }\n", nombre)
            assertTrue("[$nombre] «Cerrar» restaura la copia con el aviso sin preguntar a la libreta",
                cuerpo.contains("paymentAttemptLedger::aprobacionPendienteDeGuardar") && cuerpo.contains("clearApprovalNotSavedState(restaurado)"))
        }
    }

    @Test
    fun `P2 Codex r5-5 y 6 No se pudo imprimir y el recibo no esconden ni contradicen el aviso`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        val error = entre(pantalla, "is PaymentState.PrintError -> {", "PaymentErrorContent(", "PaymentScreen")
        assertTrue("el error de impresión esconde «NO vuelvas a cobrar»", error.contains("previousState.takeIf { it.aprobacionSinGuardar }?.pendingSyncMessage"))
        assertTrue("el aviso del error de impresión no va en ámbar (Codex r11)",
            entre(pantalla, "is PaymentState.PrintError -> {", "onCancel = viewModel::dismissPrintError", "PaymentScreen").contains("aviso = avisoD13"))
        // Encargo 1df453 (Codex r1 #5): un solo texto, cierto también con el aviso de D13 y con la sesión cerrada.
        assertTrue("el recibo dice «se sincronice» con el aviso de D13",
            pantalla.contains("\"El ticket estará disponible en cuanto Avoqado registre el pago\"") &&
                !pantalla.contains("en cuanto el pago se sincronice"))
    }

    @Test
    fun `hz 52f9dbb7 D3 un reembolso hecho y sin registrar no dice Cobro aprobado`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        for (texto in listOf(
            "if (isRefund) \"Reembolso aprobado\" else \"Cobro aprobado\"",
            "if (isRefund) \"El ticket estará disponible en cuanto Avoqado registre el reembolso\"",
            "isRefund -> \"Correo y WhatsApp estarán disponibles en cuanto Avoqado registre el reembolso\"",
        )) assertTrue("falta: $texto", pantalla.contains(texto))
    }

    @Test
    fun `P2 Codex r7-2 el error de impresion no repone el aviso de una copia vieja`() {
        for ((nombre, archivo) in variantes) {
            val fuente = fuente(archivo)
            assertEquals("[$nombre] queda un PrintError con la copia sin revisar", 0, fuente.split("previousState = currentState\n").size - 1)
            // Encargo 1df453 (na16c21f): los 7 pasan por mostrarErrorDeImpresion, que guarda el éxito vigente y lo revisa aquí.
            assertEquals("[$nombre] los 7 PrintError pasan por mostrarErrorDeImpresion", 7,
                fuente.split(", currentState, llaveDelCobro").size - 1) // D19: los 5 del recibo llevan además `deRecibo = true`
            val cuerpo = entre(fuente, "private fun mostrarErrorDeImpresion(", "\n    }\n", nombre)
            assertTrue("[$nombre] mostrarErrorDeImpresion no revisa el aviso de D13",
                cuerpo.contains("previousState = exitoParaElErrorDeImpresion(base)"))
        }
    }

    @Test
    fun `P2 Codex r8 en el kiosco el aviso de D13 no corta la espera del recibo`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        assertTrue("el kiosco cierra la venta a los 12 s sin recibo",
            pantalla.contains("val avisoQueCortaLaEspera = currentState.pendingSyncMessage != null && !currentState.aprobacionSinGuardar") &&
                pantalla.contains("currentState.recordingLostMessage != null || avisoQueCortaLaEspera"))
        assertTrue("el kiosco espera el recibo sin mostrar el aviso (Codex r9)",
            pantalla.contains("aviso = currentState.pendingSyncMessage?.takeIf { currentState.aprobacionSinGuardar }"))
        val aprobado = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/components/PaymentApprovedScreen.kt").readText()
        assertTrue("el aviso del kiosco no va en ámbar (Codex r10)",
            entre(aprobado, "aviso?.let {", "\n            }\n", "PaymentApprovedScreen").contains("avoqadoColors.statusWarning.copy(alpha = 0.12f)"))
    }
}
