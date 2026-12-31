package com.jaac.avoqado_tpv.core.presentation.components

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import com.jaac.avoqado_tpv.core.data.network.PendingVerificationDto
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.payment.presentation.PendingVerificationItem
import com.jaac.avoqado_tpv.features.refund.presentation.RefundConfirmationScreen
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
import java.time.Instant

/**
 * hz:ce2d6088:D5. Estas pantallas pintaban siempre la hora del centro. El instante cruza la medianoche a propósito: a las 04:30 UTC del 16
 * de enero en Cancún son las 23:30 del 15, en el centro las 22:30 y en Tijuana las 20:30.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
class HoraDelNegocioEnPantallaTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private val instante = "2026-01-16T04:30:00Z"

    private fun dice(hora: String, pantalla: @Composable () -> Unit) {
        // La letra de la app vive en los recursos y estas pruebas no los cargan.
        compose.setContent { AvoqadoTheme { MaterialTheme(typography = Typography()) { pantalla() } } }
        compose.onAllNodesWithText(hora, substring = true).assertCountEquals(1)
    }

    @Composable
    private fun Franja(zona: String) = ShiftStatusBanner(
        shift = Shift(
            id = "c1", venueId = "v1", staffId = "s1", staffName = "Ana", startTime = instante, endTime = null, status = ShiftStatus.OPEN,
            startingCash = BigDecimal.ZERO, endingCash = null, totalSales = BigDecimal.ZERO, totalTips = BigDecimal.ZERO, totalOrders = 0,
            totalCashPayments = BigDecimal.ZERO, totalCardPayments = BigDecimal.ZERO, totalVoucherPayments = BigDecimal.ZERO,
            totalOtherPayments = BigDecimal.ZERO, totalProductsSold = 0, durationMinutes = 45,
        ),
        zona = VenueTimeZone.zona(zona), onClick = {},
    )

    @Composable
    private fun Reembolso(zona: String) = RefundConfirmationScreen(
        paymentId = "p1", orderNumber = "ORD-1", originalAmount = BigDecimal("150.00"), originalTipAmount = BigDecimal.ZERO,
        paymentMethod = "Tarjeta", createdAt = Instant.parse(instante), zona = VenueTimeZone.zona(zona), merchantAccountId = "m1",
        blumonSerialNumber = "", onNavigateBack = {}, onConfirmRefund = { _, _, _ -> },
    )

    @Composable
    private fun PorVerificar(zona: String) = PendingVerificationItem(
        item = PendingVerificationDto(
            id = "1", paymentId = "p1", amount = 499.0, orderNumber = "SN1", date = instante, serialNumbers = emptyList(),
            isPortabilidad = false, photos = emptyList(), requiredPhotos = 1,
        ),
        zona = VenueTimeZone.zona(zona), isUploading = false, onTakePhoto = { _, _ -> },
    )

    @Test
    fun `la caja de Inicio, en Cancun`() = dice("Inicio: 23:30") { Franja("America/Cancun") }

    @Test
    fun `la caja de Inicio, en Tijuana`() = dice("Inicio: 20:30") { Franja("America/Tijuana") }

    @Test
    fun `la caja de Inicio, en el centro sigue igual`() = dice("Inicio: 22:30") { Franja("America/Mexico_City") }

    @Test
    fun `Confirmar reembolso, en Cancun`() = dice("2026, 23:30") { Reembolso("America/Cancun") }

    @Test
    fun `Confirmar reembolso, en Tijuana`() = dice("2026, 20:30") { Reembolso("America/Tijuana") }

    @Test
    fun `cobros por verificar, en Cancun`() = dice("2026, 23:30") { PorVerificar("America/Cancun") }

    @Test
    fun `cobros por verificar, en Tijuana`() = dice("2026, 20:30") { PorVerificar("America/Tijuana") }
}
