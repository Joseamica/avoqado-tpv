package com.jaac.avoqado_tpv.features.shift.presentation

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.shift.data.repository.LocalShiftPage
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftSummary
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigDecimal

/** hz:ce2d6088:D2. «Cerrar caja» y el historial prometían que el cierre «se envía», también con una apertura que el SERVIDOR rechazó. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
class CerrarCajaRechazadaTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private fun pintar(rechazada: Boolean, conConteo: Boolean = false) = compose.setContent {
        val cero = BigDecimal.ZERO
        AvoqadoTheme { MaterialTheme(typography = Typography()) {
            CloseShiftDialog(
                Shift(id = "s", venueId = "v", staffId = "p", staffName = "", startTime = "2026-12-30T10:00:00Z", endTime = null,
                    status = ShiftStatus.OPEN, startingCash = cero, endingCash = null, totalSales = cero, totalTips = cero, totalOrders = 0,
                    totalCashPayments = cero, totalCardPayments = cero, totalVoucherPayments = cero, totalOtherPayments = cero,
                    totalProductsSold = 0, financialTotalsKnown = false),
                onDismiss = {}, onConfirm = {}, cashReconciliationEnabled = conConteo, aperturaRechazada = rechazada,
            )
        } }
    }

    @Test fun `con la apertura rechazada no promete que el cierre se envia`() {
        pintar(true)
        compose.onNodeWithText("no se va a enviar solo", substring = true).assertIsDisplayed()
        compose.onNodeWithText("se envía después", substring = true).assertDoesNotExist()
        // Codex r1 #2: con un cobro por resolver el cierre se frena; tampoco se promete que se guarda.
        compose.onNodeWithText("Si no queda ningún cobro por resolver", substring = true).assertIsDisplayed()
    }

    /** Codex r2 #2: con el conteo prendido es otra ventanita. */
    @Test fun `contando el efectivo tambien avisa que ese cierre no se envia solo`() {
        pintar(true, conConteo = true)
        compose.onNodeWithText("Contar efectivo").assertIsDisplayed()
        compose.onNodeWithText("no se va a enviar solo", substring = true).assertIsDisplayed()
    }

    @Test fun `contando el efectivo de una caja normal no sale el aviso`() {
        pintar(false, conConteo = true)
        compose.onNodeWithText("Cuenta todo el efectivo físico antes de cerrar la caja.").assertIsDisplayed()
    }

    /** Codex r2 #5: el historial decía «CLOSED · envío PENDING» de una caja que nunca se va a enviar. */
    @Test fun `el historial del aparato dice que la caja rechazada espera revision`() {
        val rechazada = LocalShiftSessionEntity("s", "v", "LOCAL", openingStatus = "REVIEW", originalOpenedAt = "2026-12-30T10:00:00Z",
            startingCash = "0.00", openedByStaffId = "p", localStatus = "CLOSED", closeOperationId = "c", closeStatus = "PENDING",
            createdAt = 1, updatedAt = 1)
        val nueva = rechazada.copy(localSessionId = "n", openingStatus = "CONFIRMED", localStatus = "OPEN", closeOperationId = null, closeStatus = "NONE")
        compose.setContent { AvoqadoTheme { MaterialTheme(typography = Typography()) {
            LocalCajaContent(CajaLocalPresentation(nueva, LocalShiftSummary(null, null, "OPEN", "CONFIRMED", "NONE", null)),
                false, true, true, false, {}, {}, {}, {}, { _, _ -> }, {}, LocalShiftPage(2, listOf(nueva, rechazada), 0))
        } } }
        compose.onNodeWithText("Ver detalles").performClick()
        val renglon = hasText("2026-12-30T10:00:00Z · Caja pendiente de revisión")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(renglon)
        compose.onNode(renglon).assertIsDisplayed()
        compose.onNodeWithText("envío", substring = true).assertDoesNotExist()
    }

    @Test fun `las demas cajas dicen lo de siempre`() {
        pintar(false)
        compose.onNodeWithText("se envía después de las ventas pendientes", substring = true).assertIsDisplayed()
    }
}
