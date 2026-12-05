package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import org.junit.Test
import java.math.BigDecimal

/** D8 (hz:1d10e3f9:D8): en «Cobrar» de una mesa, sin «Cobrar» ni efectivo ni tarjeta, con la razón; con el permiso, como hoy. */
class TableCheckoutSinPermisoDeCobrarTest {

    private val cuentaLeida = TableCheckoutState(
        isLoading = false,
        check = OrderDetail(id = "orden-1", total = BigDecimal("450.00"), amountLeft = BigDecimal("450.00")),
        remaining = BigDecimal("450.00"),
    )

    @Test
    fun sin_permiso_tarjeta_y_efectivo_en_gris_con_la_razon() {
        val state = cuentaLeida.copy(sinPermisoDeCobrar = PermisoDeCobrar.MOTIVO)

        assertThat(state.cardPaymentEnabled).isFalse()
        assertThat(state.cardPaymentDisabledReason).isEqualTo(PermisoDeCobrar.MOTIVO)
        assertThat(state.efectivoBloqueadoPor).isEqualTo(PermisoDeCobrar.MOTIVO)
        // Una sola frase en el pie: el aviso de arriba, sin repetirla como razón de la tarjeta.
        val pie = avisosDelPie(state, cardSupportsThisSplit = true)
        assertThat(pie.aviso).isEqualTo(PermisoDeCobrar.MOTIVO)
        assertThat(pie.razonDeLaTarjeta).isNull()
        assertThat(pie.puedeReintentar).isFalse()
    }

    @Test
    fun con_el_permiso_nada_cambia() {
        assertThat(cuentaLeida.cardPaymentEnabled).isTrue()
        assertThat(cuentaLeida.efectivoBloqueadoPor).isNull()
    }
}
