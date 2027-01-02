package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** hz:3f9045b4:D3: sin alguno de los dos permisos que pide el SERVIDOR, «Cupón» sale en gris con su razón. */
class MotivoSinCuponTest {
    @Test
    fun con_los_dos_permisos_o_sin_lista_conocida_no_se_apaga() {
        assertThat(motivoSinCupon(setOf("discounts:apply", "coupons:redeem"))).isNull()
        assertThat(motivoSinCupon(null)).isNull()
    }

    @Test
    fun sin_canjear_cupones_lo_dice() {
        assertThat(motivoSinCupon(setOf("discounts:apply"))).isEqualTo("Este cupón lo canjea alguien con permiso de cupones")
    }

    @Test
    fun sin_aplicar_descuentos_lo_dice() {
        assertThat(motivoSinCupon(setOf("coupons:redeem"))).isEqualTo("Este descuento lo da alguien con permiso de descuentos")
    }
}
