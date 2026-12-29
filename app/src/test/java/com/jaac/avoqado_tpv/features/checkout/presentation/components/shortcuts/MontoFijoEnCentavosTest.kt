package com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** hz:ec8ddb18:D1 · Descuento › «Monto fijo»: 19.99 quedaba en −$19.98 y el cliente pagaba un centavo de más. */
class MontoFijoEnCentavosTest {

    @Test
    fun `cada importe con centavos descuenta justo lo que se escribio`() {
        val mal = (1..20_000).filter { montoFijoEnCentavos("%d.%02d".format(it / 100, it % 100), 20_000) != it }

        assertThat(mal).isEmpty()
    }

    @Test
    fun `nunca descuenta mas que la venta, tampoco con un numero enorme`() {
        assertThat(montoFijoEnCentavos("150.01", 15_000)).isEqualTo(15_000)
        assertThat(montoFijoEnCentavos("99999999999999", 15_000)).isEqualTo(15_000)
    }

    @Test
    fun `lo que todavia se esta escribiendo`() {
        assertThat(montoFijoEnCentavos(".", 15_000)).isEqualTo(0)
        assertThat(montoFijoEnCentavos("19.", 15_000)).isEqualTo(1_900)
        assertThat(montoFijoEnCentavos(".5", 15_000)).isEqualTo(50)
        assertThat(montoFijoEnCentavos("19.9", 15_000)).isEqualTo(1_990)
        assertThat(montoFijoEnCentavos("19.999", 15_000)).isEqualTo(2_000)
    }
}
