package com.jaac.avoqado_tpv.features.permissions.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.ReintentoDeEfectivo
import com.jaac.avoqado_tpv.features.payment.domain.RetryContext
import com.jaac.avoqado_tpv.features.payment.presentation.CobroDeMesa
import com.jaac.avoqado_tpv.features.payment.presentation.PuertaDelLector
import com.jaac.avoqado_tpv.features.payment.presentation.RevisionDelLector
import com.jaac.avoqado_tpv.features.payment.presentation.sinEmpezarOtroCobro
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import java.io.File

/**
 * hz:77a30fe8:D2: con la sucursal suspendida se apaga EMPEZAR un cobro; el que ya va termina y su resultado se ve. Las pruebas de JVM del repo
 * no montan Compose: las reglas se prueban corriendo y el cableado de las pantallas se lee de la fuente, como en [PermisoDeCobrarTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SucursalSuspendidaTest {
    private val base = "src/main/java/com/jaac/avoqado_tpv"
    private val pax = File("$base/features/payment/presentation/PaymentScreen.kt").readText()
    private val nexgo = File("$base/features/payment/presentation/angelpay/AngelPayPaymentScreen.kt").readText()

    private fun error(reintento: ReintentoDeEfectivo? = null, efectivo: Boolean = false) = PaymentState.Error(
        message = "Tarjeta rechazada", showCashFallback = efectivo,
        context = RetryContext(amount = "100.00", tipAmount = "0.00", rating = null, merchantAccountId = "m1", reintentoDeEfectivo = reintento),
    )

    // region — la fuente única del motivo

    @Test
    fun `la suspension va primero y luego el permiso, en la misma funcion que ya usan las tres pantallas de cobro`() {
        val fuente = File("$base/features/permissions/presentation/PermisoDeCobrar.kt").readText()
        val funcion = fuente.substringAfter("fun rememberMotivoSinPermisoDeCobrar(): String?")
        assertThat(funcion).contains("return rememberMotivoDeSucursalSuspendida() ?: motivo")
        // Reactivo: un latido que llega con la pantalla abierta la cambia.
        assertThat(fuente.substringAfter("fun rememberMotivoDeSucursalSuspendida(): String?")).contains("sucursalSuspendidaId.collectAsState")
        for (pantalla in listOf(pax, nexgo, File("$base/features/tables/presentation/TableCheckoutScreen.kt").readText())) {
            assertThat(pantalla).contains("rememberMotivoSinPermisoDeCobrar()")
        }
    }

    @Test
    fun `Pago rapido en Inicio sale en gris con su insignia, primero la suspension`() {
        val inicio = File("$base/core/presentation/screens/WelcomeScreen.kt").readText().replace("\r\n", "\n")
        assertThat(inicio).contains("val quickPayEnabled = canOperate && canWork && sinPermisoDeCobrar == null && sucursalSuspendida == null")
        val insignia = inicio.substringAfter("val quickPayBadge = when {").substringBefore("else -> null")
        assertThat(insignia.indexOf("PermisoDeCobrar.INSIGNIA_SUSPENDIDA")).isAtLeast(0)
        assertThat(insignia.indexOf("PermisoDeCobrar.INSIGNIA_SUSPENDIDA")).isLessThan(insignia.indexOf("PermisoDeCobrar.INSIGNIA\n"))
    }

    // endregion

    // region — un cobro en curso no se toca

    /**
     * Si el motivo aparece a media propina, lectura, «Procesando…» o con el resultado a la vista, esas ramas no lo leen: siguen igual. Sólo lo
     * leen «Forma de pago» (gris) y, en la PAX, el error (sin «Reintentar»). Una rama nueva que lo lea rompe esta prueba a propósito.
     */
    @Test
    fun `propina, lectura, procesando y resultado no leen el motivo`() {
        val ramasPax = ramas(pax, "PaymentState")
        for (r in listOf("CollectingRating", "CollectingTip", "ConfiguringKernel", "DetectingCard", "Processing", "Success", "PrintError", "Verifying")) {
            assertThat(ramasPax.getValue(r)).doesNotContain("motivoSinPermiso")
        }
        assertThat(ramasPax.filterValues { "motivoSinPermiso" in it }.keys).containsExactly("SelectingMerchant", "Error")

        val ramasNexgo = ramas(nexgo, "AngelPayPaymentState")
        for (r in listOf(
            "CollectingRating", "CollectingTip", "LaunchingAngelPay", "LaunchingAngelPaySdk", "WaitingForResult", "Charging", "ProcessingCash",
            "RecordingPayment", "Success", "Queued", "ResultadoIncierto", "Error",
        )) assertThat(ramasNexgo.getValue(r)).doesNotContain("motivoSinPermiso")
        assertThat(ramasNexgo.filterValues { "motivoSinPermiso" in it }.keys).containsExactly("SelectingMerchant")
    }

    /** Cuando aparece el motivo, lo único que corre solo es soltar la puerta: nadie sale de la pantalla ni reinicia el cobro. */
    @Test
    fun `al aparecer el motivo solo se suelta la puerta del lector`() {
        for (pantalla in listOf(pax, nexgo)) {
            assertThat(pantalla).contains("LaunchedEffect(motivoSinPermiso) { if (motivoSinPermiso != null) puerta.soltar() }")
            assertThat(Regex("LaunchedEffect\\([^)]*motivoSinPermiso").findAll(pantalla).count()).isEqualTo(1)
        }
    }

    /** Las ramas de la pantalla (`is Estado.X -> { … }`), de la primera a la última, por nombre. */
    private fun ramas(pantalla: String, estado: String): Map<String, String> {
        val cuerpo = pantalla.substring(pantalla.indexOf("is $estado.CollectingRating -> {\n", pantalla.indexOf("when (val currentState = state) {")))
        val inicios = Regex("\n {16}is $estado\\.(\\w+) -> \\{").findAll("\n                $cuerpo").toList()
        val texto = "\n                $cuerpo"
        return inicios.mapIndexed { i, m ->
            m.groupValues[1] to texto.substring(m.range.first, inicios.getOrNull(i + 1)?.range?.first ?: texto.length.coerceAtMost(m.range.first + 4_000))
        }.toMap()
    }

    // endregion

    // region — el error de la PAX y la puerta del lector

    @Test
    fun `P1 tras un rechazo no se ofrece Reintentar ni Cobrar en Efectivo`() {
        val e = sinEmpezarOtroCobro(error(efectivo = true), PermisoDeCobrar.MOTIVO_SUSPENDIDA)
        assertThat(e.canRetry).isFalse()
        assertThat(e.showCashFallback).isFalse()
        assertThat(e.message).isEqualTo("Tarjeta rechazada")
    }

    /** El cliente ya pagó y el dinero está en el cajón: «Reintentar» aquí sólo lo REGISTRA. */
    @Test
    fun `P1 un efectivo ya recibido que no se registró conserva Reintentar`() {
        for (reintento in ReintentoDeEfectivo.entries) {
            assertThat(sinEmpezarOtroCobro(error(reintento), PermisoDeCobrar.MOTIVO_SUSPENDIDA).canRetry).isTrue()
        }
    }

    @Test
    fun `sin motivo el error queda igual`() {
        assertThat(sinEmpezarOtroCobro(error(efectivo = true), null)).isEqualTo(error(efectivo = true))
    }

    @Test
    fun `la PAX pinta esos botones y dice por que faltan`() {
        val rama = ramas(pax, "PaymentState").getValue("Error")
        assertThat(rama).contains("val ofrece = sinEmpezarOtroCobro(currentState, motivoSinPermiso)")
        // hz:4583764e:D3: los botones de meses salen de lo que ofrece `ofrece`; sin `canRetry` no hay ninguno (`BotonesDeMesesTest`).
        assertThat(rama).contains("val botones = botonesDeMeses(ofrece)")
        assertThat(rama).contains("canRetry = botones.reintentar != null,")
        assertThat(rama).contains("showCashFallback = ofrece.showCashFallback &&")
        assertThat(rama).contains("aviso = motivoSinPermiso.takeIf { ofrece != currentState },")
        // El cobro con tarjeta sin respuesta se sigue consultando y declarando, con la sucursal suspendida o no.
        val recuperacion = rama.substringAfter("if (recoveryAttemptId != null && !isRefundMode) {").substringBefore("} else PaymentErrorContent(")
        assertThat(recuperacion).contains("BlumonRecoveryContent(")
        assertThat(recuperacion).doesNotContain("motivoSinPermiso")
        assertThat(recuperacion).doesNotContain("ofrece")
    }

    /** En la Nexgo «Reintentar» no cobra: regresa a «Forma de pago», que ya sale en gris con la razón. */
    @Test
    fun `en la Nexgo Reintentar solo regresa a Forma de pago`() {
        val vm = File("$base/features/payment/presentation/angelpay/AngelPayPaymentViewModel.kt").readText()
        val reintentar = vm.substringAfter("fun retryAfterError() {").substringBefore("\n    }\n")
        assertThat(reintentar).contains("navigateToStep(PrePaymentNextStep.SELECT_MERCHANT")
        assertThat(Regex("start\\w*(Payment|Cobro)\\(|launch\\w*\\(").containsMatchIn(reintentar)).isFalse()
        assertThat(ramas(nexgo, "AngelPayPaymentState").getValue("SelectingMerchant"))
            .contains("motivoSinTarjeta = motivoSinPermiso ?: currentState.motivoSinTarjeta")
    }

    /** Codex código r1 #1: ya abiertas, cobraban aunque detrás todo saliera en gris. */
    @Test
    fun `las ventanas de meses sin intereses se cierran si la tarjeta se apaga con ellas abiertas`() {
        val fuente = File("$base/features/payment/presentation/MerchantSelectionContent.kt").readText()
        val alApagarse = fuente.substringAfter("LaunchedEffect(motivoSinTarjeta) {", missingDelimiterValue = "").substringBefore("\n    }")
        assertThat(alApagarse).contains("motivoSinTarjeta != null")
        // Toda ventana que puede arrancar la tarjeta está en la lista: una nueva sin cerrar aquí pone esto en rojo.
        val ventanas = Regex("if \\((show\\w+)\\) \\{\\s+AlertDialog\\(").findAll(fuente).map { it.groupValues[1] }.toList()
        assertThat(ventanas).containsAtLeast("showPromotionDialog", "showMsiDialog")
        for (ventana in ventanas - "showCryptoMinAmountDialog") assertThat(alApagarse).contains("$ventana = false")
    }

    @Test
    fun `soltar la puerta quita la pregunta del efectivo y tira la revision, sin registrar nada`() {
        var registrados = 0
        var lectores = 0
        val respuesta = CompletableDeferred<RevisionDelLector>()
        val alcance = TestScope(UnconfinedTestDispatcher())
        val puerta = PuertaDelLector(CobroDeMesa(false, { respuesta.await() }, regresar = {}), alcance).also { it.llegoAlFrente() }

        puerta.cobrarEnEfectivo("100.00") { registrados++ }
        puerta.soltar()
        respuesta.complete(RevisionDelLector.Sigue)
        puerta.aplicar(tarjeta = false)
        puerta.confirmar()
        assertThat(puerta.porConfirmar).isNull()
        assertThat(registrados).isEqualTo(0)

        // Y la tarjeta: con «Tarjeta» en gris por el motivo, una revisión que contesta tarde no abre el lector.
        val otra = PuertaDelLector(CobroDeMesa(false, { RevisionDelLector.Sigue }, regresar = {}), alcance).also { it.llegoAlFrente() }
        otra.abrir { lectores++ }
        otra.aplicar(tarjeta = false)
        assertThat(lectores).isEqualTo(0)
    }

    // endregion
}
