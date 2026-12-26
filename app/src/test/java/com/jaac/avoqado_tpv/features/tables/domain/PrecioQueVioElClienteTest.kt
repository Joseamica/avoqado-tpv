package com.jaac.avoqado_tpv.features.tables.domain

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio
import org.junit.Test

/** hz:nube0000:na9926fa: el aviso usa las palabras de la tableta (`avisoDeCambioDePrecio` de avoqado-android). */
class PrecioQueVioElClienteTest {

    @Test
    fun dice_lo_que_ahora_cuesta_del_producto_y_de_su_extra_una_vez_cada_uno() {
        val bajo = CambioDePrecio("p", "Café", null, 2000, 1500)
        val extraSubio = CambioDePrecio("p", "Café", "m", 1000, 125000)

        assertThat(avisoDeCambioDePrecio(listOf(bajo, extraSubio, bajo)))
            .isEqualTo("Café bajó de precio: ahora cuesta $15.00.\nUn extra de Café cambió de precio: ahora cuesta $1,250.00.")
    }

    @Test
    fun una_respuesta_rara_no_truena_ni_inventa_un_aviso() {
        val raros = Gson().fromJson("""[{"productName":"Café"},{"unitPriceCents":1500},{}]""", Array<CambioDePrecio>::class.java).toList()
        assertThat(avisoDeCambioDePrecio(raros)).isNull()
        assertThat(avisoDeCambioDePrecio(emptyList())).isNull()
    }
}
