package com.jaac.avoqado_tpv.features.tables.domain

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:5fad4f26:D12. La hoja de extras de Mesas con la misma regla que «Cobrar» (`SeleccionDeExtras.kt`, D9) y que el POS de ANDROID:
 * en un grupo con «repetir» la misma opción se elige varias veces, hasta su `maxQuantity` y el máximo del grupo; cada vez cuenta para
 * el mínimo, y el mínimo sólo se exige en un grupo obligatorio. Caso real: «Salsas» obligatorio, mínimo 2, con sólo «Verde» y
 * «repetir»: el MESERO mandaba «Verde» UNA vez, se cobraba $10 en vez de $20 y el grupo quedaba incompleto.
 */
class SeleccionDeExtrasDeMesasTest {

    /** Auditoría r4 #3: el menú del SERVIDOR llega con la hoja abierta; «Roja» ya no está y «Verde» subió. */
    @Test
    fun D4_con_el_menu_nuevo_la_opcion_que_ya_no_esta_no_cuenta_y_las_demas_llevan_su_precio() {
        val antes = emptyList<ExtraElegido>().mas(salsas(verde, roja), verde, 1).mas(salsas(verde, roja), roja, 1)
        val nuevo = salsas(verde.copy(price = BigDecimal("12.00")))

        val ahora = conElMenuDeAhora(listOf(nuevo), antes)

        assertThat(ahora.map { it.extra.name to it.extra.price }).containsExactly("Verde" to BigDecimal("12.00"))
        assertThat(faltaElegir(nuevo, ahora)).isTrue()
        assertThat(conElMenuDeAhora(emptyList(), antes)).isEmpty()
    }

    private val verde = MenuModifier(id = "m-verde", name = "Verde", price = BigDecimal("10.00"))
    private val roja = MenuModifier(id = "m-roja", name = "Roja", price = BigDecimal.ZERO)

    private fun salsas(
        vararg opciones: MenuModifier,
        obligatorio: Boolean = true,
        min: Int? = 2,
        max: Int? = null,
        repetir: Boolean = true,
        varias: Boolean = true,
    ) = MenuModifierGroup(
        id = "g-salsas", name = "Salsas", type = if (varias) "MULTIPLE_CHOICE" else "SINGLE_CHOICE", required = obligatorio,
        modifiers = opciones.toList(), minSelections = min, maxSelections = max, allowMultiple = varias, allowRepeat = repetir,
    )

    private fun List<ExtraElegido>.mas(grupo: MenuModifierGroup, extra: MenuModifier, veces: Int = 1) =
        (1..veces).fold(this) { lista, _ -> sumarExtra(lista, grupo, extra) }

    @Test fun `el caso del encargo - Salsas minimo 2 con solo Verde se completa con Verde dos veces y cobra $20`() {
        val grupo = salsas(verde)
        val una = emptyList<ExtraElegido>().mas(grupo, verde)
        assertThat(faltaElegir(grupo, una)).isTrue()
        assertThat(textoDelBoton(listOf(grupo), una)).isEqualTo("Selecciona Salsas")

        val dos = una.mas(grupo, verde)
        assertThat(faltaElegir(grupo, dos)).isFalse()
        assertThat(textoDelBoton(listOf(grupo), dos)).isEqualTo("Agregar")

        // La ronda manda el id repetido y la línea cobra el extra las dos veces.
        val linea = PendingRoundCart.Line(productId = "p", name = "Tacos", unitPrice = BigDecimal("50.00"), modifiers = alCarrito(listOf(grupo), dos))
        assertThat(linea.modifiers.map { it.id }).containsExactly("m-verde", "m-verde")
        assertThat(linea.effectiveUnitPrice).isEqualToIgnoringScale(BigDecimal("70.00"))
    }

    @Test fun `con cantidad 3 la linea cobra los extras repetidos por cada pieza`() {
        val grupo = salsas(verde)
        val elegidos = emptyList<ExtraElegido>().mas(grupo, verde, 2)
        val linea = PendingRoundCart.Line(productId = "p", name = "Tacos", unitPrice = BigDecimal("50.00"), quantity = 3, modifiers = alCarrito(listOf(grupo), elegidos))
        assertThat(linea.lineTotal).isEqualToIgnoringScale(BigDecimal("210.00"))
    }

    @Test fun `el tope de la opcion y el maximo del grupo mandan los dos`() {
        val verdeTope2 = verde.copy(maxQuantity = 2)
        val grupo = salsas(verdeTope2, roja, min = 1, max = 3)
        var lista = emptyList<ExtraElegido>().mas(grupo, verdeTope2, 5)
        assertThat(vecesElegida(lista, grupo, verdeTope2)).isEqualTo(2)
        lista = lista.mas(grupo, roja, 5)
        assertThat(elegidasEnElGrupo(lista, grupo)).isEqualTo(3)
        assertThat(puedeSumar(lista, grupo, roja)).isFalse()
    }

    @Test fun `restar quita una vez y en cero ya no resta`() {
        val grupo = salsas(verde)
        val dos = emptyList<ExtraElegido>().mas(grupo, verde, 2)
        val una = restarExtra(dos, grupo, verde)
        assertThat(vecesElegida(una, grupo, verde)).isEqualTo(1)
        assertThat(restarExtra(restarExtra(una, grupo, verde), grupo, verde)).isEmpty()
    }

    @Test fun `un grupo que no repite deja cada opcion una sola vez`() {
        val grupo = salsas(verde, roja, repetir = false, min = null)
        val lista = emptyList<ExtraElegido>().mas(grupo, verde, 3)
        assertThat(vecesElegida(lista, grupo, verde)).isEqualTo(1)
    }

    @Test fun `un grupo opcional nunca bloquea aunque traiga minimo`() {
        val grupo = salsas(verde, obligatorio = false, min = 2)
        assertThat(faltaElegir(grupo, emptyList())).isFalse()
        assertThat(textoDelBoton(listOf(grupo), emptyList())).isEqualTo("Agregar")
    }

    @Test fun `un grupo obligatorio con minimo 0 guardado pide al menos una`() {
        val grupo = salsas(verde, min = 0)
        assertThat(minimoExigido(grupo)).isEqualTo(1)
        assertThat(faltaElegir(grupo, emptyList())).isTrue()
    }

    @Test fun `radio - tocar otra opcion la cambia y la obligatoria no se quita`() {
        val grupo = salsas(verde, roja, varias = false, repetir = false, min = null)
        val conVerde = alternarExtra(emptyList(), grupo, verde)
        val conRoja = alternarExtra(conVerde, grupo, roja)
        assertThat(conRoja.map { it.extra.id }).containsExactly("m-roja")
        assertThat(alternarExtra(conRoja, grupo, roja)).isEqualTo(conRoja)
    }

    @Test fun `casilla - tocar la elegida la quita y una nueva respeta el maximo del grupo`() {
        val grupo = salsas(verde, roja, repetir = false, min = null, max = 1, obligatorio = false)
        val conVerde = alternarExtra(emptyList(), grupo, verde)
        assertThat(alternarExtra(conVerde, grupo, roja)).isEqualTo(conVerde)
        assertThat(alternarExtra(conVerde, grupo, verde)).isEmpty()
    }

    @Test fun `un catalogo viejo sin repetir que pide 2 con una sola opcion se dice, no deja al mesero atorado en silencio`() {
        val viejo = salsas(verde, repetir = false)
        assertThat(minimoInalcanzable(viejo)).isTrue()
        assertThat(textoDelBoton(listOf(viejo), emptyList<ExtraElegido>().mas(viejo, verde))).isEqualTo("Falta actualizar el menú")
        assertThat(minimoInalcanzable(salsas(verde))).isFalse()
        assertThat(minimoInalcanzable(salsas(verde.copy(maxQuantity = 1)))).isTrue()
    }

    @Test fun `al carrito los extras salen en el orden de los grupos y se leen 2x Verde`() {
        val tamano = MenuModifierGroup(id = "g-tam", name = "Tamaño", type = "SINGLE_CHOICE", required = true, modifiers = listOf(roja.copy(id = "m-grande", name = "Grande")), allowMultiple = false)
        val grupo = salsas(verde)
        val elegidos = emptyList<ExtraElegido>().mas(grupo, verde, 2).let { alternarExtra(it, tamano, tamano.modifiers.first()) }
        val carrito = alCarrito(listOf(tamano, grupo), elegidos)
        assertThat(carrito.map { it.id }).containsExactly("m-grande", "m-verde", "m-verde").inOrder()
        assertThat(etiquetaDeExtras(carrito.map { it.id to it.name })).isEqualTo("Grande, 2x Verde")
    }

    @Test fun `lo enviado se junta por la opcion del menu - dos Verde de grupos distintos no son 2x Verde`() {
        // Aplanado por el SERVIDOR (`flattenOrderModifiers`): `id` es la opción del menú.
        val salsa = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier(id = "m-verde-salsa", name = "Verde")
        val guarnicion = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier(id = "m-verde-guarn", name = "Verde")
        assertThat(etiquetaDeExtrasEnviados(listOf(salsa, guarnicion))).isEqualTo("Verde, Verde")
        assertThat(etiquetaDeExtrasEnviados(listOf(salsa, salsa))).isEqualTo("2x Verde")
        // Sin aplanar: `id` es el renglón y la opción viene en `modifierId`.
        val renglon1 = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier(id = "r1", modifierId = "m-verde-salsa", name = "Verde")
        val renglon2 = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier(id = "r2", modifierId = "m-verde-salsa", name = "Verde")
        assertThat(etiquetaDeExtrasEnviados(listOf(renglon1, renglon2))).isEqualTo("2x Verde")
        assertThat(etiquetaDeExtrasEnviados(emptyList())).isNull()
    }

    @Test fun `la etiqueta sin repetidos sale igual que antes`() {
        assertThat(etiquetaDeExtras(listOf("a" to "Queso", "b" to "Tocino"))).isEqualTo("Queso, Tocino")
        assertThat(etiquetaDeExtras(emptyList())).isNull()
    }
}
