package com.jaac.avoqado_tpv.features.shift.presentation

import android.app.Application
import android.content.ComponentName
import android.view.MotionEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.shift.data.repository.LocalShiftPage
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligationPage
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftSummary
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import com.jaac.avoqado_tpv.features.tables.presentation.ActividadSinRecursos
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.math.BigDecimal

/** hz:ce2d6088:D2. «Cerrar caja» prometía que el cierre «se envía después», también con una apertura que el SERVIDOR rechazó. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
class CerrarCajaRechazadaTest {
    private val compose = createAndroidComposeRule<ActividadSinRecursos>()

    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ActividadSinRecursos::class.java))
        }
    }).around(compose)

    private var rechazada by mutableStateOf(false)

    private fun pintar(rechazada: Boolean, conConteo: Boolean = false) { this.rechazada = rechazada; compose.setContent {
        val cero = BigDecimal.ZERO
        AvoqadoTheme { MaterialTheme(typography = Typography()) {
            CloseShiftDialog(
                Shift(id = "s", venueId = "v", staffId = "p", staffName = "", startTime = "2026-12-30T10:00:00Z", endTime = null,
                    status = ShiftStatus.OPEN, startingCash = cero, endingCash = null, totalSales = cero, totalTips = cero, totalOrders = 0,
                    totalCashPayments = cero, totalCardPayments = cero, totalVoucherPayments = cero, totalOtherPayments = cero,
                    totalProductsSold = 0, durationMinutes = 0, financialTotalsKnown = false),
                onDismiss = {}, onConfirm = {}, cashReconciliationEnabled = conConteo, aperturaRechazada = this.rechazada,
            )
        } }
    } }

    @Test fun `con la apertura rechazada no promete que el cierre se envia`() {
        pintar(true)
        compose.onNodeWithText("se enviará cuando el servidor acepte la caja", substring = true).assertIsDisplayed()
        compose.onNodeWithText("se envía después", substring = true).assertDoesNotExist()
        // Codex r1 #2: con un cobro por resolver el cierre se frena; tampoco se promete que se guarda.
        compose.onNodeWithText("Si no queda ningún cobro por resolver", substring = true).assertIsDisplayed()
    }

    /** Codex r2 #2: con el conteo prendido es otra ventanita. */
    @Test fun `contando el efectivo tambien avisa que ese cierre no se envia solo`() {
        pintar(true, conConteo = true)
        compose.onNodeWithText("Contar efectivo").assertIsDisplayed()
        compose.onNodeWithText("se enviará cuando el servidor acepte la caja", substring = true).assertIsDisplayed()
    }

    /** Codex r4 #1: la CAJERA ya está en «¿Cerrar sin conteo?» cuando vuelve la red y el SERVIDOR rechaza la apertura. */
    @Test fun `cerrar sin conteo avisa aunque el rechazo llegue con la confirmacion abierta`() {
        pintar(false, conConteo = true)
        compose.onNodeWithText("Cerrar sin conteo").performClick()
        compose.onNodeWithText("La caja se cerrará, pero no quedará un conteo para revisar.").assertIsDisplayed()
        rechazada = true
        compose.onNodeWithText("se enviará cuando el servidor acepte la caja", substring = true).assertIsDisplayed()
        compose.onNodeWithText("No quedará un conteo para revisar", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Sí, cerrar sin conteo").assertIsDisplayed()
    }

    @Test fun `contando el efectivo de una caja normal no sale el aviso`() {
        pintar(false, conConteo = true)
        compose.onNodeWithText("Cuenta todo el efectivo físico antes de cerrar la caja.").assertIsDisplayed()
    }

    /** hz:ce2d6088:D3 (Codex código r1 #3): el aviso de la apertura tapaba el del reembolso. Y «1 registros» era un error de escritura. */
    @Test fun `registros de esta caja dice los dos avisos y cuenta en singular`() {
        val pago = LocalShiftObligation("PAYMENT", "7", 1, "MANAGED", null)
        compose.setContent { AvoqadoTheme { MaterialTheme(typography = Typography()) {
            LocalCajaReviewDialog(LocalCajaReview("s", LocalShiftObligationPage(1, listOf(pago), 0), error = "No se pudo leer el motivo de un reembolso."),
                "El servidor no aceptó la apertura de esta caja.", onDismiss = {}, onPage = {}, onCash = {}, onCrypto = {}, onRetry = {})
        } } }
        compose.onNodeWithText("El servidor no aceptó la apertura de esta caja.").assertIsDisplayed()
        compose.onNodeWithText("No se pudo leer el motivo de un reembolso.").assertIsDisplayed()
        compose.onNodeWithText("1 registro que el cierre espera").assertIsDisplayed()
    }

    /** hz:ce2d6088:D4 · Decía «2026-12-30T23:45:43Z · CLOSED · envío PENDING»: la hora es la del negocio (aquí Cancún, −5). */
    @Test fun `el historial del aparato dice la hora del negocio y el estado en llano`() {
        val caja = LocalShiftSessionEntity("c1", "v", "LOCAL", openingStatus = "CONFIRMED", originalOpenedAt = "2026-12-30T23:45:43Z", startingCash = "50.00",
            openedByStaffId = "p", localStatus = "CLOSED", closeOperationId = "x", closeStatus = "PENDING", createdAt = 1, updatedAt = 1)
        compose.setContent { AvoqadoTheme { MaterialTheme(typography = Typography()) {
            LocalCajaContent(CajaLocalPresentation(caja, LocalShiftSummary(BigDecimal("50.00"), null, "CLOSED", "CONFIRMED", "PENDING", null)), false, true, true, false,
                {}, {}, {}, {}, { _, _ -> }, {}, LocalShiftPage(1, listOf(caja), 0), zona = VenueTimeZone.zona("America/Cancun"))
        } } }
        compose.onNodeWithText("Ver detalles").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("1 caja guardada · 1-1"))
        compose.onNodeWithText("1 caja guardada · 1-1").assertIsDisplayed()   // decía «1 cajas guardadas»
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("18:45 · Cierre pendiente", substring = true))
        compose.onNodeWithText("18:45 · Cierre pendiente", substring = true).assertIsDisplayed()
    }

    /** Opus código r2 #2: le pedía el toque a quien no la puede mandar. */
    @Test fun `a quien no puede revisar la caja no le pide volver a mandarla`() {
        compose.setContent { AvoqadoTheme { MaterialTheme(typography = Typography()) {
            LocalCajaReviewDialog(LocalCajaReview("s", error = TEXTO_SIN_PERMISO_DE_REVISAR), "Toca «Actualizar / enviar»",
                onDismiss = {}, onPage = {}, onCash = {}, onCrypto = {}, onRetry = {})
        } } }
        compose.onNodeWithText(TEXTO_SIN_PERMISO_DE_REVISAR).assertIsDisplayed()
        compose.onNodeWithText("Toca «Actualizar / enviar»").assertDoesNotExist()
    }

    /** hz:ce2d6088:D7 (PAX, 31-dic): en «Consultando…» la ventana se encoge y el segundo toque caía fuera de ella y la cerraba. */
    @Test fun `un toque fuera de registros de esta caja no la cierra y Volver si`() {
        var cierres = 0
        var consultando by mutableStateOf(true)
        compose.setContent { AvoqadoTheme { MaterialTheme(typography = Typography()) {
            LocalCajaReviewDialog(LocalCajaReview("s", busy = consultando), null, onDismiss = { cierres++ }, onPage = {}, onCash = {}, onCrypto = {}, onRetry = {})
        } } }
        fun tocarFuera() = compose.runOnIdle { listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach {
            ShadowDialog.getLatestDialog().onTouchEvent(MotionEvent.obtain(0, 0, it, -50f, -50f, 0)) } }
        compose.onNodeWithText("Consultando…").assertIsDisplayed()
        tocarFuera()
        consultando = false   // ya contestó: vuelve a cambiar de tamaño
        compose.onNodeWithText("Lista pendiente de confirmar").assertIsDisplayed()
        tocarFuera()
        compose.runOnIdle { assertThat(cierres).isEqualTo(0) }

        // Con el SERVIDOR colgado la consulta tarda ~29 s: se sale con «Volver» o con la tecla de atrás.
        consultando = true
        compose.onNodeWithText("Volver").performClick()
        compose.runOnIdle { assertThat(cierres).isEqualTo(1) }
        compose.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.runOnIdle { assertThat(cierres).isEqualTo(2) }
    }

    @Test fun `las demas cajas dicen lo de siempre`() {
        pintar(false)
        compose.onNodeWithText("se envía después de las ventas pendientes", substring = true).assertIsDisplayed()
    }
}
