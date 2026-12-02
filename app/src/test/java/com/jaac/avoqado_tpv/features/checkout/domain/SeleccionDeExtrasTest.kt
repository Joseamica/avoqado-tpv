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

    // Codex r2 #1 y #2: la hoja abierta NO cambia de producto sola. Sólo se cierra (y avisa) si llega un catálogo en el que ESE
    // producto cambió de grupos, de precio o de disponibilidad respecto al que se abrió; si no, se queda con lo elegido.
    private val tacos = Product(
        id = "p-1", name = "Tacos", sku = "t", price = BigDecimal("50"), categoryId = "c", categoryName = "Tacos",
        description = null, emoji = "", imageUrl = null, available = true, modifierGroups = listOf(salsas(verde, repetir = false)),
    )

    @Test fun `el mismo catalogo otra vez no cierra la hoja aunque traiga otra hora`() {
        val refresco = tacos.copy(catalogAt = "2026-12-02T10:00:00Z")

        assertThat(productoCambio(tacos, listOf(tacos), listOf(refresco))).isFalse()
        assertThat(productoCambio(tacos, listOf(tacos), listOf(tacos.copy(price = BigDecimal("50.00"))))).isFalse()
    }

    @Test fun `el producto escaneado mas nuevo que el catalogo pintado no se cambia por la copia vieja`() {
        val escaneado = tacos.copy(modifierGroups = listOf(salsas(verde)))

        assertThat(productoCambio(escaneado, listOf(tacos), listOf(tacos))).isFalse()
        assertThat(productoCambio(escaneado, listOf(tacos), listOf(escaneado))).isFalse()
    }

    @Test fun `un catalogo nuevo con otros grupos, otro precio, agotado o sin el producto cierra la hoja`() {
        val conOtroGrupo = tacos.copy(modifierGroups = listOf(salsas(verde), salsas(roja).copy(id = "g-extra", name = "Extra")))

        assertThat(productoCambio(tacos, listOf(tacos), listOf(conOtroGrupo))).isTrue()
        assertThat(productoCambio(tacos, listOf(tacos), listOf(tacos.copy(price = BigDecimal("55"))))).isTrue()
        assertThat(productoCambio(tacos, listOf(tacos), listOf(tacos.copy(available = false)))).isTrue()
        assertThat(productoCambio(tacos, listOf(tacos), emptyList())).isTrue()
    }

    // Codex r3 #1: la cajera toca un resultado de búsqueda (de la lista de antes) justo cuando llega el catálogo con un grupo
    // obligatorio nuevo: el catálogo «al abrir» ya es el nuevo, así que la regla de r2 no lo ve. Se compara contra la copia más
    // NUEVA (por `catalogAt`): al abrir y al tocar «Agregar al carrito».
    @Test fun `una hoja abierta con una copia mas vieja que la del catalogo esta vencida`() {
        val deLaBusqueda = tacos.copy(catalogAt = "2026-12-02T10:00:00Z")
        val conObligatorioNuevo = tacos.copy(
            catalogAt = "2026-12-02T10:05:00Z",
            modifierGroups = tacos.modifierGroups + salsas(roja).copy(id = "g-nuevo", name = "Tortilla"),
        )

        assertThat(hojaVencida(deLaBusqueda, listOf(conObligatorioNuevo), listOf(conObligatorioNuevo))).isTrue()
    }

    @Test fun `una hoja con la copia mas nueva o igual no esta vencida`() {
        val escaneado = tacos.copy(catalogAt = "2026-12-02T10:05:00Z", modifierGroups = listOf(salsas(verde)))
        val pintadoViejo = tacos.copy(catalogAt = "2026-12-02T10:00:00Z")
        val mismoRefrescado = tacos.copy(catalogAt = "2026-12-02T10:09:00Z")

        assertThat(hojaVencida(escaneado, listOf(pintadoViejo), listOf(pintadoViejo))).isFalse()
        assertThat(hojaVencida(pintadoViejo, listOf(mismoRefrescado), listOf(mismoRefrescado))).isFalse()
        assertThat(hojaVencida(escaneado, listOf(tacos), listOf(tacos))).isFalse() // sin hora en el catálogo: no se sabe, no se cierra
        assertThat(hojaVencida(tacos, listOf(tacos), emptyList())).isTrue() // la regla de r2 sigue: ya no está
    }

    // Codex r2 #3: el botón no actualiza nada, sólo baja a las instrucciones.
    @Test fun `el boton de un grupo que no se puede completar dice ver como actualizar`() {
        val copiaVieja = salsas(verde, repetir = false).copy(allowMultiple = false)

        assertThat(textoDelBotonPendiente(copiaVieja)).isEqualTo("Ver cómo actualizar")
        assertThat(textoDelBotonPendiente(salsas(verde))).isEqualTo("Selecciona Salsas")
    }

    // r2 #4 (opcional): un extra gratis llega del SERVIDOR como 0.0; con `==` salía «-$0.00» en la hoja y en el ticket.
    @Test fun `un extra gratis con escala no sale con signo menos`() {
        assertThat(extra("m-entera", "Entera", "0.0").formattedPrice).isEqualTo("Gratis")
        assertThat(extra("m-entera", "Entera", "0.00").formattedPrice).isEqualTo("Gratis")
        assertThat(verde.formattedPrice).isEqualTo("+$10.00")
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
