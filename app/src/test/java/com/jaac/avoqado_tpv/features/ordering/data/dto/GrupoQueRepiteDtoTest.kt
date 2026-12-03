package com.jaac.avoqado_tpv.features.ordering.data.dto

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.mappers.toDomain
import com.jaac.avoqado_tpv.core.data.local.mappers.toEntity
import com.jaac.avoqado_tpv.features.checkout.domain.alternarExtra
import com.jaac.avoqado_tpv.features.checkout.domain.dejaRepetir
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toDomain
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:5fad4f26:D9. `GET /tpv/venues/{v}/products` manda en cada `modifierGroups[].group` el `ModifierGroup` de Prisma (con
 * `allowMultiple` y `allowRepeat`) y sus opciones activas (con `maxQuantity`; `price` es Decimal y llega como texto). La TPV los
 * tiene que leer, y guardarlos en el catálogo sin red, o el grupo vuelve a «cada opción una vez».
 */
class GrupoQueRepiteDtoTest {

    private val delServidor = """
        {"id":"g-salsas","venueId":"v-1","name":"Salsas","description":null,"required":true,"allowMultiple":true,
         "minSelections":2,"maxSelections":null,"allowRepeat":true,"displayOrder":0,"active":true,
         "modifiers":[
           {"id":"m-verde","groupId":"g-salsas","name":"Verde","price":"10","maxQuantity":3,"displayOrder":0,"active":true},
           {"id":"m-roja","groupId":"g-salsas","name":"Roja","price":"0","maxQuantity":null,"displayOrder":1,"active":true}
         ]}
    """.trimIndent()

    private fun grupo(json: String) = Gson().fromJson(json, ModifierGroupDto::class.java).toDomain()

    @Test fun `la TPV lee repetir, varias y el tope de cada opcion`() {
        val salsas = grupo(delServidor)

        assertThat(salsas.allowMultiple).isTrue()
        assertThat(salsas.allowRepeat).isTrue()
        assertThat(salsas.dejaRepetir).isTrue()
        assertThat(salsas.modifiers.map { it.maxQuantity }).containsExactly(3, null).inOrder()
    }

    @Test fun `un servidor viejo que no los manda deja cada opcion una vez`() {
        val viejo = grupo("""{"id":"g","name":"Salsas","required":false,"displayOrder":0,"modifiers":[{"id":"m","name":"Verde","price":10,"displayOrder":0}]}""")

        assertThat(viejo.dejaRepetir).isFalse()
        assertThat(viejo.modifiers.single().maxQuantity).isNull()
    }

    // Codex r1 #4: el SERVIDOR no manda `type`; un grupo de una sola opción («Leche», allowMultiple=false) se leía como casillas.
    @Test fun `seleccion unica del servidor se lee como radio y elegir otra reemplaza a la anterior`() {
        val leche = grupo(
            """{"id":"g-leche","name":"Leche","required":true,"allowMultiple":false,"allowRepeat":false,"minSelections":1,
               "maxSelections":null,"displayOrder":0,"modifiers":[
                 {"id":"m-entera","name":"Entera","price":"0","displayOrder":0},
                 {"id":"m-deslac","name":"Deslactosada","price":"5","displayOrder":1}]}""",
        )
        val entera = leche.modifiers[0]
        val deslactosada = leche.modifiers[1]

        assertThat(leche.type).isEqualTo(ModifierType.SINGLE_CHOICE)
        val elegidos = alternarExtra(alternarExtra(emptyList(), leche, entera), leche, deslactosada)
        assertThat(elegidos.map { it.modifierId }).containsExactly("m-deslac")
    }

    @Test fun `varias del servidor se lee como casillas y sin el dato se queda la regla de antes`() {
        assertThat(grupo(delServidor).type).isEqualTo(ModifierType.MULTIPLE_CHOICE)
        val sinDato = grupo("""{"id":"g","name":"Salsas","required":false,"displayOrder":0,"modifiers":[]}""")
        assertThat(sinDato.type).isEqualTo(ModifierType.MULTIPLE_CHOICE)
        val conTipo = grupo("""{"id":"g","name":"Término","type":"SINGLE_CHOICE","required":true,"displayOrder":0,"modifiers":[]}""")
        assertThat(conTipo.type).isEqualTo(ModifierType.SINGLE_CHOICE)
    }

    @Test fun `el catalogo guardado para vender sin red conserva repetir y el tope`() {
        val tacos = Product(
            id = "p-1", name = "Tacos", sku = "t-1", price = BigDecimal("50"), categoryId = "c-1", categoryName = "Tacos",
            description = null, emoji = "", imageUrl = null, available = true, modifierGroups = listOf(grupo(delServidor)),
        )

        val guardado = tacos.toEntity(venueId = "v-1", cachedAt = 0L).toDomain()

        assertThat(guardado.modifierGroups.single().dejaRepetir).isTrue()
        assertThat(guardado.modifierGroups.single().modifiers.map { it.maxQuantity }).containsExactly(3, null).inOrder()
    }
}
