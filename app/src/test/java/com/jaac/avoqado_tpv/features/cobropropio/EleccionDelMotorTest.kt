package com.jaac.avoqado_tpv.features.cobropropio

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.dto.MerchantAccountDto
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalDto
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentFlowOrigin
import org.junit.Test

/**
 * La elección de la Task 7 (v4 punto 6, D1, D3): pura y síncrona. Con el lector del motor nunca da `ComoHoy`; en un proceso del
 * SDK siempre lo da. Corre en sandbox, donde la PAX cobra con Blumon (K14).
 */
class EleccionDelMotorTest {

    private fun cuenta(id: String = "cm1caja0001", serie: String? = "SERIE00099", posId: String? = "4321") = MerchantAccountDto(
        id = id,
        displayName = "Caja",
        providerCode = "BLUMON",
        serialNumber = serie,
        posId = posId,
        environment = "SANDBOX",
        merchantId = null,
        credentials = null,
        providerConfig = null,
        isActive = true,
    )

    private fun config(bandera: Boolean?, cuentas: List<MerchantAccountDto> = listOf(cuenta())) = TerminalConfigData(
        terminal = TerminalDto(
            id = "term-1", serialNumber = "SN-001", name = "Terminal 1", type = "TPV_ANDROID",
            status = "ACTIVE", venueId = "venue-1", venue = null,
        ),
        merchantAccounts = cuentas,
        tpvSettings = null,
        inHouseSdkEnabled = bandera,
    )

    private val af = AfiliacionDelMotor("cm1caja0001", "SERIE00099", "4321")

    /** Una venta de Pago rápido elegible; cada prueba cambia sólo lo suyo. */
    private data class Venta(
        val config: TerminalConfigData?,
        val orderId: String? = null,
        val conSolicitudDelPos: Boolean = false,
        val msi: Int? = null,
        val propinaCentavos: Long = 0,
        val origen: PaymentFlowOrigin = PaymentFlowOrigin.FAST,
        val isSkipReviewFlow: Boolean = false,
        val cuentaElegida: String? = "cm1caja0001",
        val serieElegida: String? = "SERIE00099",
        val posIdElegido: String? = "4321",
    )

    private fun elegible() = Venta(config(true))

    private fun Venta.elegir(lectorDelMotor: Boolean = true) = eleccionDelMotor(
        config, orderId, conSolicitudDelPos, msi, propinaCentavos, origen, isSkipReviewFlow,
        cuentaElegida, serieElegida, posIdElegido, lectorDelMotor,
    )

    // Las entradas de a–j (y la elegible): en un proceso del SDK, todas dan `ComoHoy` (k).
    private fun entradas() = listOf(
        elegible(),
        Venta(config(null)), Venta(config(false)), Venta(null), Venta(config(true, emptyList())),
        elegible().copy(orderId = "orden-1"),
        elegible().copy(msi = 3),
        elegible().copy(conSolicitudDelPos = true),
        elegible().copy(propinaCentavos = 100),
        elegible().copy(cuentaElegida = "cm1caja0002"),
        elegible().copy(serieElegida = "SERIE00098"),
        elegible().copy(posIdElegido = "4322"),
    )

    @Test fun `a sin bandera, sin config o sin afiliacion da no se pudo preparar`() {
        assertThat(Venta(config(null)).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(Venta(config(false)).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(Venta(null).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(Venta(config(true, emptyList())).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(Venta(config(true, listOf(cuenta(), cuenta(id = "cm1caja0002")))).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
    }

    @Test fun `b pago rapido elegible con el motor`() {
        assumeElMotorSeOfrece()
        assertThat(elegible().elegir()).isEqualTo(EleccionDelMotor.ConElMotor(af))
    }

    @Test fun `c con orden solo pago rapido`() {
        assumeElMotorSeOfrece()
        assertThat(elegible().copy(orderId = "orden-1").elegir()).isEqualTo(EleccionDelMotor.SoloPagoRapido)
    }

    @Test fun `d con msi solo pago rapido`() {
        assumeElMotorSeOfrece()
        assertThat(elegible().copy(msi = 3).elegir()).isEqualTo(EleccionDelMotor.SoloPagoRapido)
    }

    @Test fun `e con solicitud del pos solo pago rapido`() {
        assumeElMotorSeOfrece()
        assertThat(elegible().copy(conSolicitudDelPos = true).elegir()).isEqualTo(EleccionDelMotor.SoloPagoRapido)
    }

    @Test fun `h cuenta o serie elegida distinta de la del motor da no se pudo preparar`() {
        assertThat(elegible().copy(cuentaElegida = "cm1caja0002").elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(elegible().copy(cuentaElegida = null).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(elegible().copy(serieElegida = "SERIE00098").elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
    }

    @Test fun `i con propina solo pago rapido`() {
        assumeElMotorSeOfrece()
        assertThat(elegible().copy(propinaCentavos = 100).elegir()).isEqualTo(EleccionDelMotor.SoloPagoRapido)
        assertThat(elegible().copy(propinaCentavos = 1).elegir()).isEqualTo(EleccionDelMotor.SoloPagoRapido)
    }

    @Test fun `j posId distinto da no se pudo preparar`() {
        assertThat(elegible().copy(posIdElegido = "4322").elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
    }

    @Test fun `k en un proceso del SDK todo es como hoy`() {
        for (venta in entradas() + listOf(elegible().copy(origen = PaymentFlowOrigin.KIOSK), elegible().copy(isSkipReviewFlow = true))) {
            assertThat(venta.elegir(lectorDelMotor = false)).isEqualTo(EleccionDelMotor.ComoHoy)
        }
    }

    @Test fun `l sin orden no basta para decir pago rapido`() {
        assumeElMotorSeOfrece()
        val noSonPagoRapido = listOf(
            elegible().copy(origen = PaymentFlowOrigin.KIOSK),
            elegible().copy(origen = PaymentFlowOrigin.SERIALIZED),
            elegible().copy(isSkipReviewFlow = true),
        )
        for (venta in noSonPagoRapido) {
            assertThat(venta.elegir(lectorDelMotor = true)).isEqualTo(EleccionDelMotor.SoloPagoRapido)
            assertThat(venta.elegir(lectorDelMotor = false)).isEqualTo(EleccionDelMotor.ComoHoy)
        }
    }

    @Test fun `con el lector del motor nunca es como hoy`() {
        for (venta in entradas()) assertThat(venta.elegir(lectorDelMotor = true)).isNotEqualTo(EleccionDelMotor.ComoHoy)
    }
}
