package com.jaac.avoqado_tpv.features.kiosk.presentation.components

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierGroup
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:5fad4f26:D9 (Codex r2 #4). Desde que un grupo sin «varias» del dashboard se lee como opción única, el kiosco lo pinta como
 * radio. En un grupo OPCIONAL el segundo toque tiene que quitar la opción, como lo hacía la casilla; en uno obligatorio se queda.
 */
class KioskOpcionUnicaTest {

    private val avena = ProductModifier("m-avena", "Leche de avena", BigDecimal("12.00"), ModifierType.SINGLE_CHOICE)
    private val entera = ProductModifier("m-entera", "Entera", BigDecimal.ZERO, ModifierType.SINGLE_CHOICE)

    private fun leche(required: Boolean) = ModifierGroup(
        id = "g-leche", name = "Leche", modifiers = listOf(avena, entera), type = ModifierType.SINGLE_CHOICE, required = required,
    )

    @Test fun `en un grupo opcional el segundo toque quita la opcion`() {
        val grupo = leche(required = false)
        val una = alternarOpcionUnica(emptyMap(), grupo, avena)

        assertThat(una).containsExactly("g-leche", avena)
        assertThat(alternarOpcionUnica(una, grupo, avena)).isEmpty()
    }

    @Test fun `en un grupo obligatorio el segundo toque la deja y otra la reemplaza`() {
        val grupo = leche(required = true)
        val una = alternarOpcionUnica(emptyMap(), grupo, avena)

        assertThat(alternarOpcionUnica(una, grupo, avena)).isEqualTo(una)
        assertThat(alternarOpcionUnica(una, grupo, entera)).containsExactly("g-leche", entera)
    }
}
