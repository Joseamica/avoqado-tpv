package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.core.domain.automaticos.ponDeLaTabla
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.domain.ExtraElegido
import com.jaac.avoqado_tpv.features.tables.domain.alternarExtra
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.math.BigDecimal

/** hz:9a3fa1e1:D4 (22-dic): el menú de Mesas y «Por enviar», pintados de verdad: qué se lee y qué responde al dedo. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class MenuDeMesasTest {

    @After
    fun cerrar() {
        cerrarPantallas()
        VenueTimeZone.invalidateCache()
    }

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

    // hz:2eb4740a:D13: el descuento que se pone solo

    private val feliz = AutomaticoDelRenglon("r1", "Hora feliz", 20.0, "firma-1", "2026-12-29T18:59:00Z")
    private val cafe = PendingRoundCart.Line(productId = "p", name = "Café", unitPrice = BigDecimal("50.00"), automatico = feliz)

    @Test
    fun D13_debajo_del_producto_se_lee_su_descuento_y_su_quitar_no_se_confunde_con_el_del_producto() {
        val pedidos = mutableListOf<Any>()

        val fila = nodos { PendingLineRow(cafe, seEdita = true, onCantidad = { pedidos += it }, onQuitarAutomatico = { pedidos += it }) }

        assertThat(fila.textos()).containsExactly("Café", "$50.00", "Hora feliz (20 %)", "−$10.00", "Quitar", "1", "Quitar producto").inOrder()
        fila.queSeTocan().single { it.seLlama("Quitar Hora feliz de Café") }.tocar()
        fila.queSeTocan().single { it.seLlama("Quitar Café") }.tocar()
        assertThat(pedidos).containsExactly(true, 0).inOrder()
    }

    /** hz:2eb4740a:D14 */
    @Test
    fun D14_un_monto_dice_sus_pesos_por_pieza_en_el_renglon_y_en_la_hoja_de_extras() {
        val monto = feliz.copy(nombre = "Cafés", porcentaje = 0.0, montoCents = 1000)
        val fila = nodos { PendingLineRow(cafe.copy(quantity = 3, automatico = monto), seEdita = false, onCantidad = {}) }
        assertThat(fila.textos()).containsExactly("3× Café", "$150.00", "Cafés ($10 c/u)", "−$30.00").inOrder()

        val tacos = MenuProduct(id = "p", name = "Tacos", price = BigDecimal("50.00"), modifierGroups = listOf(salsas()))
        val hoja = nodos(enVentana = true) { HojaDeExtras(tacos, onDismiss = {}, onConfirm = { _, _ -> }, automatico = monto) }
        hoja.queSeTocan().single { it.seLlama("Uno más") }.tocar()
        assertThat(laVentanaAhora().textos()).containsAtLeast("Cafés ($10 c/u)", "−$20.00", "Agregar 2 · $80.00")
    }

    @Test
    fun D13_quitado_se_ofrece_volver_a_ponerlo_sin_decir_que_rebaja() {
        val pedidos = mutableListOf<Boolean>()

        val fila = nodos { PendingLineRow(cafe.copy(automaticoQuitado = true), seEdita = true, onCantidad = {}, onQuitarAutomatico = { pedidos += it }) }

        assertThat(fila.textos()).containsExactly("Café", "$50.00", "Hora feliz (20 %)", "Volver a poner", "1", "Quitar producto").inOrder()
        fila.queSeTocan().single { it.seLlama("Volver a poner Hora feliz de Café") }.tocar()
        assertThat(pedidos).containsExactly(false)
    }

    @Test
    fun D13_lo_que_ya_va_en_camino_ensena_su_descuento_sin_boton_y_lo_quitado_ya_no_se_nombra() {
        val fila = nodos { PendingLineRow(cafe, seEdita = false, onCantidad = {}) }
        assertThat(fila.textos()).containsExactly("1× Café", "$50.00", "Hora feliz (20 %)", "−$10.00").inOrder()
        assertThat(fila.queSeTocan()).isEmpty()

        assertThat(nodos { PendingLineRow(cafe.copy(automaticoQuitado = true), seEdita = false, onCantidad = {}) }.textos()).containsExactly("1× Café", "$50.00")
    }

    @Test
    fun D13_un_descuento_que_no_rebaja_ni_un_centavo_no_se_ensena() {
        val fila = nodos { PendingLineRow(cafe.copy(automatico = feliz.copy(porcentaje = 0.001)), seEdita = true, onCantidad = {}) }

        assertThat(fila.textos()).containsExactly("Café", "$50.00", "1", "Quitar")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun D13_con_un_nombre_largo_y_la_letra_grande_el_importe_y_los_botones_se_leen_completos() {
        conLetraGrande()
        val larga = feliz.copy(nombre = "Promoción de aniversario para bebidas calientes y postres de temporada")
        listOf(false, true).forEach { quitado ->
            val fila = nodos { PendingLineRow(cafe.copy(automatico = larga, automaticoQuitado = quitado), seEdita = true, onCantidad = {}) }

            val boton = if (quitado) "Volver a poner" else "Quitar"
            val renglones = textosPintados().associate { (nodo, medida) -> listOf(nodo).textos().single() to medida.lineCount }
            listOfNotNull("$50.00", "−$10.00".takeUnless { quitado }, boton, "Quitar producto").forEach { assertThat(renglones[it]).isEqualTo(1) }
            assertThat(textosCortados().filterNot { it.startsWith("Promoción") }).isEmpty()
            assertThat(textosPintados().maxOf { it.first.boundsInRoot.right }).isAtMost(720f)
            // 48 dp en una pantalla de 2 pixeles por dp.
            assertThat(fila.queSeTocan().single { it.seLlama("$boton ${larga.nombre} de Café") }.size.height).isAtLeast(96)
        }
    }

    @Test
    fun D13_la_hoja_de_extras_ensena_el_descuento_y_el_boton_ya_lo_trae() {
        val tacos = MenuProduct(id = "p", name = "Tacos", price = BigDecimal("50.00"), modifierGroups = listOf(salsas()))

        val hoja = nodos(enVentana = true) { HojaDeExtras(tacos, onDismiss = {}, onConfirm = { _, _ -> }, automatico = feliz) }
        assertThat(hoja.textos()).containsAtLeast("$50.00", "Hora feliz (20 %)", "−$10.00", "Agregar · $40.00")

        hoja.queSeTocan().single { it.seLlama("Uno más") }.tocar()
        hoja.queSeTocan().single { it.dice("Roja") }.tocar()
        // 20 % de 2 × ($50 + $5)
        assertThat(laVentanaAhora().textos()).containsAtLeast("−$22.00", "Agregar 2 · $88.00")
    }

    /** La hoja se abre a las 18:59; llega el menú del SERVIDOR, dan las 19:01 y entonces se toca «Agregar». */
    @Test
    fun D13_la_hoja_conserva_el_descuento_con_que_se_abrio_y_al_abrirla_otra_vez_mira_la_hora() {
        val tacos = MenuProduct(id = "p", name = "Tacos", price = BigDecimal("50.00"), modifierGroups = listOf(salsas()))
        var delServidor = tacos
        val pon = mockk<PonAutomaticos> { every { para(any(), any(), any(), any(), any()) } returns feliz; every { horaDeAgregar() } returns "2026-12-26T01:01:00Z" }
        val carrito = PendingRoundCart()
        val vm = menuDeMesas(carrito, pon) { delServidor }
        nodos { TableMenuScreen(onNavigateBack = {}, onEnviarRonda = {}, viewModel = vm) }
        laPantallaAhora().queSeTocan().single { it.dice("Tacos") }.tocar()
        assertThat(laVentanaAhora().textos()).contains("Agregar · $40.00")

        every { pon.para(any(), any(), any(), any(), any()) } returns null
        delServidor = tacos.copy(price = BigDecimal("40.00"))
        vm.load()
        laVentanaAhora().queSeTocan().single { it.dice("Agregar · $32.00") }.tocar()
        assertThat(carrito.lines.value.map { it.automatico to it.lineTotal }).containsExactly(feliz to BigDecimal("32.00"))

        laPantallaAhora().queSeTocan().single { it.dice("Tacos") }.tocar()
        assertThat(laVentanaAhora().textos()).contains("Agregar · $40.00")
    }

    /** hz:2eb4740a:D14: con la hoja abierta se lee la cuenta y ya es de alguien de un grupo (o la tablet la acaba de poner). */
    @Test
    fun D14_si_cambia_el_grupo_del_cliente_con_la_hoja_abierta_ensena_y_agrega_el_suyo() {
        val tacos = MenuProduct(id = "p", name = "Tacos", price = BigDecimal("50.00"), modifierGroups = listOf(salsas()))
        val pon = mockk<PonAutomaticos> { every { para(any(), any(), any(), any(), null) } returns null; every { para(any(), any(), any(), any(), "A") } returns feliz }
        val carrito = PendingRoundCart()
        val vm = menuDeMesas(carrito, pon) { tacos }
        nodos { TableMenuScreen(onNavigateBack = {}, onEnviarRonda = {}, viewModel = vm) }
        laPantallaAhora().queSeTocan().single { it.dice("Tacos") }.tocar()
        assertThat(laVentanaAhora().textos()).contains("Agregar · $50.00")

        carrito.cambiarDeCliente("", "A", pon)
        laVentanaAhora().queSeTocan().single { it.dice("Agregar · $40.00") }.tocar()

        assertThat(carrito.lines.value.single().automatico).isEqualTo(feliz)
    }

    /** Entre que llega la lectura y se pinta el cuadro nuevo cabe un toque: entra lo que la hoja enseñaba, y la siguiente lectura lo corrige. */
    @Test
    fun D14_si_tocan_Agregar_antes_de_que_se_pinte_el_grupo_nuevo_la_siguiente_lectura_lo_corrige() {
        val tacos = MenuProduct(id = "p", name = "Tacos", price = BigDecimal("50.00"), modifierGroups = listOf(salsas()))
        val pon = ponDeLaTabla()
        val carrito = PendingRoundCart()
        val vm = menuDeMesas(carrito, pon) { tacos }
        nodos { TableMenuScreen(onNavigateBack = {}, onEnviarRonda = {}, viewModel = vm) }
        laPantallaAhora().queSeTocan().single { it.dice("Tacos") }.tocar()
        val agregar = laVentanaAhora().queSeTocan().single { it.dice("Agregar · $45.00") }

        carrito.cambiarDeCliente("", "A", pon)
        agregar.tocar()
        assertThat(carrito.lines.value.single().automatico?.id).isEqualTo("G10")
        carrito.cambiarDeCliente("", "A", pon)

        assertThat(carrito.lines.value.single().automatico?.id).isEqualTo("A30")
    }

    private fun menuDeMesas(carrito: PendingRoundCart, pon: PonAutomaticos, delServidor: () -> MenuProduct) = TableMenuViewModel(
        repository = mockk { coEvery { getProducts(any()) } answers { Result.success(listOf(delServidor())) }; coEvery { getCategories(any()) } returns Result.success(emptyList()) },
        tableSession = TableSession(), pendingCart = carrito, deviceInfoManager = mockk { every { getVenueId() } returns "v" },
        catalogoGuardado = mockk { coEvery { disponibles(any()) } returns emptyList(); coEvery { refrescar(any()) } returns Result.success(emptyList()) },
        conexion = ConnectionStateManager(), ponAutomaticos = pon,
    )
}
