package com.jaac.avoqado_tpv.features.checkout.domain

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierGroup
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:5fad4f26:D9. La hoja de extras de «Cobrar» con la regla del POS de ANDROID (`SeleccionDeExtras.kt`): en un grupo con «repetir»
 * la misma opción se elige varias veces, hasta su `maxQuantity` y hasta el máximo del grupo, y cada vez cuenta para el mínimo; el
 * mínimo sólo se exige en un grupo obligatorio. Caso real: «Salsas» obligatorio con sólo «Verde», mínimo 2 y repetir prendido: la
 * cajera tocaba «Verde», no podía subirla a 2 y se quedaba en «Selecciona Salsas».
 */
class SeleccionDeExtrasTest {

    private fun extra(id: String, nombre: String, precio: String, maxQuantity: Int? = null) =
        ProductModifier(id, nombre, BigDecimal(precio), ModifierType.MULTIPLE_CHOICE, maxQuantity = maxQuantity)

    private val verde = extra("m-verde", "Verde", "10.00")
    private val roja = extra("m-roja", "Roja", "0")

    private fun salsas(
        vararg opciones: ProductModifier,
        required: Boolean = true,
        min: Int? = 2,
        max: Int? = null,
        repetir: Boolean = true,
    ) = ModifierGroup(
        id = "g-salsas", name = "Salsas", modifiers = opciones.toList(), type = ModifierType.MULTIPLE_CHOICE,
        required = required, minSelections = min, maxSelections = max, allowMultiple = true, allowRepeat = repetir,
    )

    private fun List<SelectedModifier>.mas(grupo: ModifierGroup, extra: ProductModifier, veces: Int = 1) =
        (1..veces).fold(this) { lista, _ -> sumarExtra(lista, grupo, extra) }

    @Test fun `grupo obligatorio con Verde repetible y minimo 2 se vende con Verde x2`() {
        val grupo = salsas(verde)
        assertThat(grupo.dejaRepetir).isTrue()

        val una = emptyList<SelectedModifier>().mas(grupo, verde)
        assertThat(faltaElegir(grupo, una)).isTrue()

        val dos = una.mas(grupo, verde)
        assertThat(vecesElegida(dos, grupo, verde)).isEqualTo(2)
        assertThat(faltaElegir(grupo, dos)).isFalse()
        assertThat(dos.map { it.modifierId }).containsExactly("m-verde", "m-verde")
    }

    @Test fun `grupo opcional con minimo no bloquea`() {
        val grupo = salsas(verde, roja, required = false, min = 2)

        assertThat(grupo.effectiveMinSelections).isEqualTo(0)
        assertThat(faltaElegir(grupo, emptyList())).isFalse()
    }

    @Test fun `grupo obligatorio sin minimo pide una, como ANDROID`() {
        val grupo = salsas(verde, min = null)

        assertThat(faltaElegir(grupo, emptyList())).isTrue()
        assertThat(faltaElegir(grupo, emptyList<SelectedModifier>().mas(grupo, verde))).isFalse()
    }

    @Test fun `tope por maxQuantity de la opcion`() {
        val verdeHasta2 = extra("m-verde", "Verde", "10.00", maxQuantity = 2)
        val grupo = salsas(verdeHasta2, roja, min = null)

        val elegidos = emptyList<SelectedModifier>().mas(grupo, verdeHasta2, veces = 3)

        assertThat(vecesElegida(elegidos, grupo, verdeHasta2)).isEqualTo(2)
        assertThat(puedeSumar(elegidos, grupo, verdeHasta2)).isFalse()
        assertThat(puedeSumar(elegidos, grupo, roja)).isTrue()
    }

    @Test fun `tope por el maximo del grupo, sumando todas sus opciones`() {
        val grupo = salsas(verde, roja, min = null, max = 3)

        val tres = emptyList<SelectedModifier>().mas(grupo, verde, veces = 2).mas(grupo, roja)

        assertThat(tres).hasSize(3)
        assertThat(puedeSumar(tres, grupo, verde)).isFalse()
        assertThat(tres.mas(grupo, roja)).isEqualTo(tres)
    }

    @Test fun `restar quita una vez`() {
        val grupo = salsas(verde, min = null)
        val dos = emptyList<SelectedModifier>().mas(grupo, verde, veces = 2)

        assertThat(restarExtra(dos, grupo, verde).map { it.modifierId }).containsExactly("m-verde")
        assertThat(restarExtra(emptyList(), grupo, verde)).isEmpty()
    }

    @Test fun `sin repetir prendido cada opcion va una vez, como siempre`() {
        val grupo = salsas(verde, roja, min = null, repetir = false)
        assertThat(grupo.dejaRepetir).isFalse()

        val una = alternarExtra(emptyList(), grupo, verde)
        assertThat(una.map { it.modifierId }).containsExactly("m-verde")
        assertThat(alternarExtra(una, grupo, verde)).isEmpty()
        assertThat(una.mas(grupo, verde)).isEqualTo(una)
    }

    @Test fun `repetir sin varias no enseña contador`() {
        val grupo = salsas(verde).copy(allowMultiple = false)

        assertThat(grupo.dejaRepetir).isFalse()
    }

    @Test fun `el total cobra el extra cada vez que se repite`() {
        val grupo = salsas(verde)
        val dos = emptyList<SelectedModifier>().mas(grupo, verde, veces = 2)

        val renglon = CartItem(
            type = CartItemType.ProductItem("p-1"), name = "Tacos", unitPriceCents = 5000, quantity = 3, selectedModifiers = dos,
        )

        assertThat(dos.sumOf { it.priceInCents }).isEqualTo(2000)
        assertThat(renglon.totalPriceCents).isEqualTo((5000 + 2000) * 3)
        assertThat(renglon.modifiersSummary).isEqualTo("2x Verde")
    }

    // Codex r1 #1: el SERVIDOR acepta un grupo obligatorio con mínimo 0 guardado; la TPV lo leía como «no hay que elegir».
    @Test fun `grupo obligatorio con minimo 0 guardado pide al menos una`() {
        val grupo = salsas(verde, min = 0)

        assertThat(grupo.effectiveMinSelections).isEqualTo(1)
        assertThat(faltaElegir(grupo, emptyList())).isTrue()
    }

    // Codex r1 #5: el catálogo guardado por la versión anterior no trae «repetir»; con una sola opción, el mínimo 2 no se alcanza.
    @Test fun `minimo que no se alcanza con las opciones de la copia guardada`() {
        val copiaVieja = salsas(verde, repetir = false).copy(allowMultiple = false)
        val unaVezCadaUna = salsas(verde, extra("m-verde-2", "Verde 2", "0"), repetir = false)
        val verdeHasta1 = salsas(extra("m-verde", "Verde", "10.00", maxQuantity = 1))
        val radioConMinimo2 = salsas(verde, roja).copy(type = ModifierType.SINGLE_CHOICE, allowMultiple = false, allowRepeat = false)

        assertThat(minimoInalcanzable(copiaVieja)).isTrue()
        assertThat(minimoInalcanzable(verdeHasta1)).isTrue()
        assertThat(minimoInalcanzable(radioConMinimo2)).isTrue()
        assertThat(minimoInalcanzable(salsas(verde))).isFalse()
        assertThat(minimoInalcanzable(unaVezCadaUna)).isFalse()
        assertThat(minimoInalcanzable(salsas(verde, required = false))).isFalse()
    }

    // Codex r1 #5: si el catálogo nuevo llega con la hoja abierta, la hoja usa el producto nuevo.
    @Test fun `la hoja abierta toma el producto del catalogo nuevo`() {
        val tacos = Product(
            id = "p-1", name = "Tacos", sku = "t", price = BigDecimal("50"), categoryId = "c", categoryName = "Tacos",
            description = null, emoji = "", imageUrl = null, available = true, modifierGroups = listOf(salsas(verde, repetir = false)),
        )
        val nuevo = tacos.copy(modifierGroups = listOf(salsas(verde)))

        assertThat(productoVigente(tacos, listOf(nuevo))).isEqualTo(nuevo)
        assertThat(productoVigente(tacos, emptyList())).isEqualTo(tacos)
    }

    // Codex r1 #6: «Verde» de dos grupos distintos son dos elecciones, no «2x Verde».
    @Test fun `opciones con el mismo nombre en grupos distintos no se juntan en el carrito`() {
        val delTaco = SelectedModifier("g-taco", "Salsa del taco", "m-verde-1", "Verde", 0)
        val aparte = SelectedModifier("g-aparte", "Salsa aparte", "m-verde-2", "Verde", 0)

        fun resumen(vararg extras: SelectedModifier) = CartItem(
            type = CartItemType.ProductItem("p-1"), name = "Tacos", unitPriceCents = 5000, selectedModifiers = extras.toList(),
        ).modifiersSummary

        assertThat(resumen(delTaco, aparte)).isEqualTo("Verde, Verde")
        assertThat(resumen(delTaco, aparte, delTaco)).isEqualTo("2x Verde, Verde")
    }
}
