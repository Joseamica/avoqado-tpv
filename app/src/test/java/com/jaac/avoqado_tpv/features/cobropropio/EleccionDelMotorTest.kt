package com.jaac.avoqado_tpv.features.cobropropio

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.dto.MerchantAccountDto
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalDto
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

    /** Una venta elegible; cada prueba cambia sólo lo suyo. */
    private data class Venta(
        val config: TerminalConfigData?,
        val msi: Int? = null,
        val cuentaElegida: String? = "cm1caja0001",
        val serieElegida: String? = "SERIE00099",
        val posIdElegido: String? = "4321",
    )

    private fun elegible() = Venta(config(true))

    private fun Venta.elegir(lectorDelMotor: Boolean = true) = eleccionDelMotor(
        config, msi, cuentaElegida, serieElegida, posIdElegido, lectorDelMotor,
    )

    // Las entradas de a–j (y la elegible): en un proceso del SDK, todas dan `ComoHoy` (k).
    private fun entradas() = listOf(
        elegible(),
        Venta(config(null)), Venta(config(false)), Venta(null), Venta(config(true, emptyList())),
        elegible().copy(msi = 3),
        elegible().copy(cuentaElegida = "cm1caja0002"),
        elegible().copy(serieElegida = "SERIE00098"),
        elegible().copy(posIdElegido = "4322"),
    )

    @Test fun `a sin config o sin una sola cuenta de blumon da no se pudo preparar`() {
        assertThat(Venta(null).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(Venta(config(true, emptyList())).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(Venta(config(true, listOf(cuenta(), cuenta(id = "cm1caja0002")))).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
    }

    @Test fun `b una venta elegible va con el motor`() {
        assumeElMotorSeOfrece()
        assertThat(elegible().elegir()).isEqualTo(EleccionDelMotor.ConElMotor(af))
    }

    /** Hito 3, entrega 4: en este proceso el SDK de Blumon no arrancó. Sin el motor, la terminal no cobraría hasta reiniciar. */
    @Test fun `apagado con el lector del motor la venta sigue con el motor`() {
        assumeElMotorSeOfrece()
        for (bandera in listOf(false, null)) {
            assertThat(Venta(config(bandera)).elegir()).isEqualTo(EleccionDelMotor.ConElMotor(af))
            assertThat(Venta(config(bandera), cuentaElegida = "cm1caja0002").elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        }
    }

    @Test fun `con meses todavia no, con su texto`() {
        assumeElMotorSeOfrece()
        assertThat(elegible().copy(msi = 3).elegir()).isEqualTo(EleccionDelMotor.TodaviaNo(TextosDelMotor.SIN_MESES))
    }

    @Test fun `h cuenta o serie elegida distinta de la del motor da no se pudo preparar`() {
        assertThat(elegible().copy(cuentaElegida = "cm1caja0002").elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(elegible().copy(cuentaElegida = null).elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
        assertThat(elegible().copy(serieElegida = "SERIE00098").elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
    }

    @Test fun `j posId distinto da no se pudo preparar`() {
        assertThat(elegible().copy(posIdElegido = "4322").elegir()).isEqualTo(EleccionDelMotor.NoSePudoPreparar)
    }

    @Test fun `k en un proceso del SDK todo es como hoy`() {
        for (venta in entradas()) {
            assertThat(venta.elegir(lectorDelMotor = false)).isEqualTo(EleccionDelMotor.ComoHoy)
        }
    }

    @Test fun `con el lector del motor nunca es como hoy`() {
        for (venta in entradas()) assertThat(venta.elegir(lectorDelMotor = true)).isNotEqualTo(EleccionDelMotor.ComoHoy)
    }
}
