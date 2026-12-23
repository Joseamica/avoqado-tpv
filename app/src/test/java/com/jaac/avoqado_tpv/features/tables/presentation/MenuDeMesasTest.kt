package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.domain.ExtraElegido
import com.jaac.avoqado_tpv.features.tables.domain.alternarExtra
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/** hz:9a3fa1e1:D4 (22-dic): el menú de Mesas y «Por enviar», pintados de verdad: qué se lee y qué responde al dedo. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class MenuDeMesasTest {

    @After
    fun cerrar() = cerrarPantallas()

    private val verde = MenuModifier(id = "verde", name = "Verde")
    private val roja = MenuModifier(id = "roja", name = "Roja", price = BigDecimal("5.00"))

    private fun salsas(maximo: Int? = null, obligatorio: Boolean = false, repetir: Boolean = false, una: Boolean = false) = MenuModifierGroup(
        id = "salsas", name = "Salsas", type = if (una) "SINGLE_CHOICE" else "MULTIPLE_CHOICE", required = obligatorio,
        modifiers = listOf(verde, roja), maxSelections = maximo, allowMultiple = !una, allowRepeat = repetir,
    )

    @Test
    fun D4_tocar_el_nombre_del_extra_lo_elige_no_solo_la_casilla() {
        val grupo = salsas()
        var elegidos = emptyList<ExtraElegido>()

        val fila = nodos { RenglonDeExtra(grupo, roja, elegidos, onCambio = { elegidos = it }) }

        assertThat(fila.textos()).containsExactly("Roja", "+$5.00")
        // Un solo blanco, y es el renglón que trae el nombre.
        assertThat(fila.queSeTocan()).hasSize(1)
        assertThat(fila.queSeTocan().single().dice("Roja")).isTrue()
        fila.queSeTocan().single().tocar()
        assertThat(elegidos.map { it.extra.id }).containsExactly("roja")
    }

    @Test
    fun D4_al_llegar_al_maximo_las_demas_se_apagan_y_la_elegida_se_puede_quitar() {
        val grupo = salsas(maximo = 1)
        val conVerde = alternarExtra(emptyList(), grupo, verde)

        assertThat(nodos { RenglonDeExtra(grupo, roja, conVerde, onCambio = {}) }.single { it.dice("Roja") }.apagado()).isTrue()
        assertThat(nodos { RenglonDeExtra(grupo, verde, conVerde, onCambio = {}) }.single { it.dice("Verde") }.apagado()).isFalse()
    }

    @Test
    fun D4_con_una_sola_opcion_por_elegir_tocar_otra_la_cambia_y_nada_se_apaga() {
        val grupo = salsas(maximo = 1, una = true)
        var elegidos = alternarExtra(emptyList(), grupo, verde)

        val fila = nodos { RenglonDeExtra(grupo, roja, elegidos, onCambio = { elegidos = it }) }
        fila.queSeTocan().single().tocar()

        assertThat(elegidos.map { it.extra.id }).containsExactly("roja")
    }

    @Test
    fun D4_la_que_se_repite_se_pide_con_mas_y_menos() {
        val grupo = salsas(repetir = true)
        var elegidos = emptyList<ExtraElegido>()

        val fila = nodos { RenglonDeExtra(grupo, verde, elegidos, onCambio = { elegidos = it }) }

        // «−» apagado (no hay ninguna) y «+».
        assertThat(fila.queSeTocan().map { it.apagado() }).containsExactly(true, false).inOrder()
        assertThat(fila.queSeTocan().last().seLlama("Una Verde más")).isTrue()
        fila.queSeTocan().last().tocar()
        assertThat(elegidos.map { it.extra.id }).containsExactly("verde")
    }

    @Test
    fun D4_el_boton_dice_cuanto_se_agrega_o_lo_que_falta_elegir() {
        val tacos = MenuProduct(id = "p", name = "Tacos", price = BigDecimal("59.00"), modifierGroups = listOf(salsas(obligatorio = true)))
        val conRoja = alternarExtra(emptyList(), tacos.modifierGroups.single(), roja)

        assertThat(textoParaAgregar(tacos, 1, emptyList())).isEqualTo("Selecciona Salsas")
        assertThat(textoParaAgregar(tacos, 1, conRoja)).isEqualTo("Agregar · $64.00")
        assertThat(textoParaAgregar(tacos, 2, conRoja)).isEqualTo("Agregar 2 · $128.00")
    }

    @Test
    fun D4_lo_obligatorio_puede_quedar_abajo_y_el_boton_que_lo_pide_lleva_ahi() {
        val extras = MenuModifierGroup(
            id = "extras", name = "Extras", type = "MULTIPLE_CHOICE", allowMultiple = true, modifiers = (1..14).map { MenuModifier("e$it", "Extra $it") },
        )
        val tacos = MenuProduct(id = "p", name = "Tacos", modifierGroups = listOf(extras, salsas(obligatorio = true, una = true)))
        var agregados = 0
        val hoja = nodos(enVentana = true) { HojaDeExtras(tacos, onDismiss = {}, onConfirm = { _, _ -> agregados++ }) }
        val salsa = hoja.first { it.dice("Roja") }
        val boton = hoja.queSeTocan().single { it.dice("Selecciona Salsas") }
        // En estas pruebas `positionInRoot` no se mueve al deslizar: se le resta lo que bajó la lista.
        val lista = hoja.firstNotNullOf { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }
        fun tapadaPorElBoton() = salsa.positionInRoot.y + salsa.size.height - lista.value() > boton.positionInRoot.y
        assertThat(tapadaPorElBoton()).isTrue()

        assertThat(boton.apagado()).isFalse()
        boton.tocar()
        esperar(2)

        assertThat(tapadaPorElBoton()).isFalse()
        assertThat(agregados).isEqualTo(0)
    }

    @Test
    fun D4_el_producto_lleva_en_su_boton_cuantos_van_en_la_ronda() {
        assertThat(nodos { ProductTile("Tacos", "$59.00", cartQuantity = 3, onClick = {}) }.textos()).containsExactly("Tacos", "$59.00", "3")
        assertThat(nodos { ProductTile("Tacos", "$59.00", cartQuantity = 0, onClick = {}) }.textos()).containsExactly("Tacos", "$59.00")
    }

    @Test
    fun D4_lo_que_falta_por_enviar_se_corrige_y_se_quita_ahi_mismo() {
        val linea = PendingRoundCart.Line(productId = "p", name = "Tacos", unitPrice = BigDecimal("59.00"), quantity = 1)
        val pedidas = mutableListOf<Int>()

        val fila = nodos { PendingLineRow(linea, seEdita = true, onCantidad = { pedidas += it }) }

        // «Tacos», su importe, la cantidad y «Quitar»; con una pieza, el − está apagado (para eso está «Quitar»).
        assertThat(fila.textos()).containsExactly("Tacos", "$59.00", "1", "Quitar")
        assertThat(fila.queSeTocan().map { it.apagado() }).containsExactly(true, false, false).inOrder()
        fila.queSeTocan()[1].tocar()
        fila.queSeTocan()[2].tocar()
        assertThat(pedidas).containsExactly(2, 0).inOrder()
    }

    @Test
    fun D4_lo_que_ya_va_en_camino_se_ve_y_no_se_toca() {
        val linea = PendingRoundCart.Line(productId = "p", name = "Tacos", unitPrice = BigDecimal("59.00"), quantity = 2)

        val fila = nodos { PendingLineRow(linea, seEdita = false, onCantidad = {}) }

        assertThat(fila.textos()).containsExactly("2× Tacos", "$118.00")
        assertThat(fila.queSeTocan()).isEmpty()
    }
}
